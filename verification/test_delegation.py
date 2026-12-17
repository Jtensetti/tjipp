from dataclasses import replace
import unittest

from delegation import AuthenticatedPerson, DelegationPolicy, Evidence


class DelegationTest(unittest.TestCase):
    def setUp(self):
        self.now = 1000.0
        self.person = AuthenticatedPerson('test:person-a', 990, 1200)
        self.requests = []
        self.policy = DelegationPolicy(audience='test:municipality-a/service', source='test:authority',
                                       permissions={'case:submit'}, resolve=self.resolve, clock=lambda: self.now)

    def resolve(self, request):
        self.requests.append(request)
        return Evidence(request, 'test:authority', 'test:grant-1', True, self.now, 900, 1100)

    def decide(self, **kwargs):
        return self.policy.decide(kwargs.pop('person', self.person), principal='test:company-a',
                                  permission=kwargs.pop('permission', 'case:submit'))

    def test_valid_grant_checked_each_time_with_new_request(self):
        self.assertTrue(self.decide().allowed)
        self.assertTrue(self.decide().allowed)
        self.assertNotEqual(self.requests[0].id, self.requests[1].id)

    def test_revocation_and_source_outage_never_reuse_previous_allowance(self):
        self.assertTrue(self.decide().allowed)
        self.policy.resolve = lambda r: replace(self.resolve(r), active=False)
        self.assertFalse(self.decide().allowed)
        def failed(r):
            raise TimeoutError('private response must not escape')
        self.policy.resolve = failed
        self.assertEqual('source_unavailable', self.decide().reason)

    def test_every_context_field_must_match(self):
        for field, value in [('id', 'old'), ('subject', 'test:person-b'), ('principal', 'test:company-b'),
                             ('audience', 'test:municipality-b/service'), ('permission', 'case:read')]:
            self.policy.resolve = lambda r: replace(self.resolve(r), request=replace(r, **{field: value}))
            with self.subTest(field=field):
                self.assertFalse(self.decide().allowed)
        self.policy.resolve = lambda r: replace(self.resolve(r), source='untrusted')
        self.assertFalse(self.decide().allowed)

    def test_cached_response_from_another_request_is_rejected(self):
        cached = []
        def resolve(r):
            if not cached:
                cached.append(self.resolve(r))
            return cached[0]
        self.policy.resolve = resolve
        self.assertTrue(self.decide().allowed)
        self.assertFalse(self.decide().allowed)

    def test_authentication_and_action_are_required_before_lookup(self):
        for person in [None, {'age_over_18': True}, replace(self.person, subject=''),
                       replace(self.person, authenticated_at=1001), replace(self.person, expires_at=1000),
                       replace(self.person, authenticated_at=700), replace(self.person, expires_at=float('nan'))]:
            with self.subTest(person=person):
                self.assertFalse(self.decide(person=person).allowed)
        self.assertFalse(self.decide(permission='case:delete').allowed)
        self.assertEqual([], self.requests)

    def test_expired_future_missing_and_non_boolean_evidence_denied(self):
        for changes in [{'valid_until': 1000}, {'valid_from': 1001}, {'checked_at': 999},
                        {'checked_at': 1001}, {'valid_until': float('inf')}, {'active': 1}, {'grant_id': ''}]:
            self.policy.resolve = lambda r: replace(self.resolve(r), **changes)
            with self.subTest(changes=changes):
                self.assertFalse(self.decide().allowed)
        for evidence in [None, True, {'active': True}]:
            self.policy.resolve = lambda r: evidence
            self.assertFalse(self.decide().allowed)

    def test_expiry_during_source_request_and_backward_clock_denied(self):
        for later in [1030, 1100, 1300, 999]:
            self.now = 1000
            def resolve(r):
                evidence = self.resolve(r)
                self.now = later
                return evidence
            self.policy.resolve = resolve
            with self.subTest(later=later):
                self.assertFalse(self.decide().allowed)

    def test_invalid_policy_rejected(self):
        args = dict(audience='a', source='s', permissions={'p'}, resolve=self.resolve)
        for update in [{'source': ''}, {'permissions': set()}, {'permissions': 'p'}, {'resolve': None},
                       {'max_auth_age': 301}, {'max_evidence_age': True}, {'max_evidence_age': float('nan')}]:
            with self.subTest(update=update), self.assertRaises(ValueError):
                DelegationPolicy(**(args | update))


if __name__ == '__main__':
    unittest.main()
