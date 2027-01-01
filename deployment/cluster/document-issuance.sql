-- Optional v7 extension. Run once as database administrator, then explicitly grant
-- EXECUTE on issue_document(text,text) to the dedicated production proofing login.
BEGIN;
CREATE SCHEMA tjipp_review AUTHORIZATION openid_owner;
SET LOCAL ROLE openid_owner;
SET LOCAL search_path=openid,pg_catalog;
DO $$ BEGIN
 IF (SELECT version FROM schema_version) IS DISTINCT FROM 7 THEN RAISE EXCEPTION 'expected v7'; END IF;
END $$;
CREATE TABLE tjipp_review.cases (
 credential text PRIMARY KEY REFERENCES profiles(credential) ON DELETE CASCADE,
 deadline bigint NOT NULL, sealed text NOT NULL CHECK(octet_length(sealed) BETWEEN 1 AND 5000000),
 opened_by name);
CREATE INDEX review_deadline ON tjipp_review.cases(deadline);
-- The normal backup reader cannot retrieve the images. A restore revokes every credential.
REVOKE ALL ON tjipp_review.cases FROM PUBLIC,openid_wallet,openid_enroller,openid_backup;

CREATE FUNCTION issue_document(target text, images text) RETURNS bigint
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,openid,pg_temp AS $$
DECLARE p profiles; accepted_choice jsonb; epoch_now bigint; tx xid:=pg_current_xact_id()::xid;
BEGIN
 PERFORM require_passport_policy_v7(target);
 SELECT * INTO STRICT p FROM profiles WHERE credential=target AND xmin=tx;
 PERFORM 1 FROM persons WHERE id=p.person FOR UPDATE;
 epoch_now:=floor(extract(epoch FROM clock_timestamp()));
 SELECT convert_from(decode(e.proof::jsonb->>'payload','base64'),'UTF8')::jsonb->'acceptance'
 INTO STRICT accepted_choice FROM credential_consents b JOIN enrollment_consents e ON e.id=b.receipt
 JOIN credentials c ON c.id=b.credential JOIN passport_evidence pe ON pe.credential=c.id
 WHERE b.credential=target AND e.subject=target AND e.withdrawn IS NULL AND e.accepted<=epoch_now
 AND e.accepted>epoch_now-300 AND c.state='PENDING_REVIEW' AND c.decision IS NULL
 AND c.xmin=tx AND b.xmin=tx AND pe.xmin=tx FOR UPDATE OF e,c;
 IF p.document_expires<=epoch_now OR accepted_choice->'termsAccepted' IS DISTINCT FROM 'true'::jsonb THEN
  RAISE EXCEPTION 'expired or incomplete proof';
 END IF;
 IF images IS NULL THEN
  IF accepted_choice->'biometricsAccepted' IS DISTINCT FROM 'true'::jsonb OR accepted_choice ? 'manualReview'
    OR EXISTS(SELECT 1 FROM profiles q JOIN credentials c ON c.id=q.credential
      WHERE q.person=p.person AND c.state='ACTIVE' AND c.expires>epoch_now) THEN
   RAISE EXCEPTION 'automatic issuance refused';
  END IF;
  UPDATE credentials SET state='ACTIVE',expires=p.document_expires,decision='tjipp:automatic' WHERE id=target;
  INSERT INTO events(credential,kind,time) VALUES(target,'ACTIVATED',epoch_now);
  INSERT INTO operator_events(actor,kind,credential) VALUES(session_user,'AUTOMATIC_ISSUANCE',target);
 ELSE
  IF accepted_choice->'biometricsAccepted' IS DISTINCT FROM 'false'::jsonb
    OR accepted_choice->'manualReview' IS DISTINCT FROM 'true'::jsonb THEN RAISE EXCEPTION 'review choice required'; END IF;
  UPDATE credentials SET decision='tjipp:review' WHERE id=target;
  INSERT INTO tjipp_review.cases(credential,deadline,sealed) VALUES(target,least(p.document_expires,epoch_now+86400),images);
 END IF;
 RETURN p.document_expires;
END $$;
REVOKE ALL ON FUNCTION issue_document(text,text) FROM PUBLIC;

CREATE FUNCTION list_reviews() RETURNS TABLE(credential text,deadline bigint)
LANGUAGE sql SECURITY DEFINER SET search_path=pg_catalog,openid,pg_temp AS $$
 SELECT r.credential,r.deadline FROM tjipp_review.cases r WHERE r.deadline>extract(epoch FROM clock_timestamp())
 ORDER BY r.deadline LIMIT 100
$$;
CREATE FUNCTION open_review(target text) RETURNS TABLE(version text,sealed text)
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,openid,pg_temp AS $$
BEGIN
 UPDATE tjipp_review.cases r SET opened_by=session_user WHERE r.credential=target
 AND r.deadline>extract(epoch FROM clock_timestamp()) AND EXISTS(
 SELECT 1 FROM credentials c JOIN credential_consents b ON b.credential=c.id
 JOIN enrollment_consents e ON e.id=b.receipt WHERE c.id=target AND c.state='PENDING_REVIEW'
 AND c.decision='tjipp:review' AND e.withdrawn IS NULL);
 IF NOT FOUND THEN RAISE EXCEPTION 'case unavailable'; END IF;
 INSERT INTO operator_events(actor,kind,credential) VALUES(session_user,'REVIEW_OPENED',target);
 RETURN QUERY SELECT p.version,r.sealed FROM tjipp_review.cases r JOIN profiles p ON p.credential=r.credential
 WHERE r.credential=target;
END $$;
REVOKE ALL ON FUNCTION list_reviews(),open_review(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION list_reviews(),open_review(text) TO openid_requester;

-- Reject only a still-pending case opened by this named reviewer.
CREATE FUNCTION decline_review(target text) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,openid,pg_temp AS $$
BEGIN
 PERFORM 1 FROM credentials c JOIN tjipp_review.cases r ON r.credential=c.id
 WHERE c.id=target AND c.state='PENDING_REVIEW' AND c.decision='tjipp:review'
 AND r.opened_by=session_user AND r.deadline>extract(epoch FROM clock_timestamp()) FOR UPDATE OF c,r;
 IF NOT FOUND THEN RAISE EXCEPTION 'case unavailable'; END IF;
 PERFORM revoke_credential(target);
 INSERT INTO operator_events(actor,kind,credential) VALUES(session_user,'REVIEW_DECLINED',target);
END $$;
REVOKE ALL ON FUNCTION decline_review(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION decline_review(text) TO openid_requester;

-- Keep the existing two different operator accounts for human review.
-- The requester must open the case before proposing a decision. A failure at
-- this point rolls back the entire approval, including any earlier revocations.
CREATE FUNCTION check_review() RETURNS trigger LANGUAGE plpgsql
SECURITY DEFINER SET search_path=pg_catalog,openid,pg_temp AS $$
DECLARE end_at bigint;
BEGIN
 IF OLD.decision='tjipp:review' AND OLD.state='PENDING_REVIEW' AND NEW.state='ACTIVE' THEN
  SELECT p.document_expires INTO STRICT end_at FROM tjipp_review.cases r
   JOIN profiles p ON p.credential=r.credential JOIN activation_proposals a ON a.credential=r.credential
   JOIN credential_consents b ON b.credential=r.credential JOIN enrollment_consents e ON e.id=b.receipt
   WHERE r.credential=OLD.id AND a.requester=r.opened_by AND a.approved_at IS NULL
   AND a.decision=NEW.decision AND a.expires>extract(epoch FROM clock_timestamp())
   AND e.withdrawn IS NULL AND r.deadline>extract(epoch FROM clock_timestamp()) FOR UPDATE OF e,r;
  -- Legacy approval revokes prior credentials first. Cancel that transaction if
  -- it would replace an unexpired credential without the holder revoking it.
  IF EXISTS(SELECT 1 FROM profiles p JOIN profiles q ON q.person=p.person
     JOIN credentials c ON c.id=q.credential WHERE p.credential=OLD.id AND c.id<>OLD.id
     AND c.expires>extract(epoch FROM clock_timestamp()) AND (c.state='ACTIVE' OR
       (c.state='REVOKED' AND c.xmin=pg_current_xact_id()::xid))) THEN
   RAISE EXCEPTION 'deactivate previous credential first';
  END IF;
  NEW.expires:=end_at;
  NEW.decision:='tjipp:manual:'||NEW.decision;
 END IF;
 IF NEW.state!='PENDING_REVIEW' THEN DELETE FROM tjipp_review.cases WHERE credential=NEW.id; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER review_guard BEFORE UPDATE OF state ON credentials FOR EACH ROW EXECUTE FUNCTION check_review();

CREATE FUNCTION withdraw_review() RETURNS trigger LANGUAGE plpgsql
SECURITY DEFINER SET search_path=pg_catalog,openid,pg_temp AS $$
BEGIN
 IF NEW.withdrawn IS NOT NULL AND EXISTS(SELECT 1 FROM credential_consents b JOIN tjipp_review.cases r
 ON r.credential=b.credential WHERE b.receipt=NEW.id AND b.credential=NEW.subject) THEN
  PERFORM revoke_credential(NEW.subject);
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER withdraw_case AFTER UPDATE OF withdrawn ON enrollment_consents FOR EACH ROW EXECUTE FUNCTION withdraw_review();

CREATE FUNCTION expire_manual_reviews() RETURNS integer LANGUAGE plpgsql
SECURITY DEFINER SET search_path=pg_catalog,openid,pg_temp AS $$
DECLARE target text; removed integer:=0;
BEGIN
 FOR target IN SELECT r.credential FROM tjipp_review.cases r JOIN credentials c ON c.id=r.credential
  WHERE r.deadline<=extract(epoch FROM clock_timestamp()) ORDER BY r.deadline LIMIT 100 FOR UPDATE OF c SKIP LOCKED LOOP
  PERFORM revoke_credential(target); removed:=removed+1;
 END LOOP;
 RETURN removed;
END $$;
REVOKE ALL ON FUNCTION expire_manual_reviews() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION expire_manual_reviews() TO openid_maintenance;
COMMIT;
