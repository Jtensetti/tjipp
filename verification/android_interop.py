"""Run the compiled Android client's protocol against the synthetic WSGI fixture."""
import argparse
from datetime import datetime, timedelta, timezone
import hashlib
import json
import os
from pathlib import Path
import secrets
import ssl
import subprocess
import tempfile
import threading
import time
from unittest.mock import patch
from wsgiref.simple_server import make_server, WSGIRequestHandler

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
import test_android_enrollment as lab
import test_enrollment_policy

FRAMEWORK_SHA256 = "6c0670454f6fcee9f1b17aa393e81d71bf26e7e6ae7c5777ed3924b062191d5b"
SOURCE = Path(__file__).parent / "interop" / "Interop.java"


class LoopbackHandler(WSGIRequestHandler):
    def get_environ(self):
        env = super().get_environ()
        env["HTTPS"] = "on"
        return env

    def log_message(self, *args):
        pass


def https_check(fixture, tmp, command):
    # Only the test JVM sees this DNS mapping and ephemeral certificate.
    host = "lab.example.test"
    fixture.make_lab(f"https://{host}:8765", secrets.token_urlsafe(32))
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, host)])
    now = datetime.now(timezone.utc)
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name)
            .serial_number(x509.random_serial_number()).public_key(key.public_key())
            .not_valid_before(now - timedelta(minutes=1)).not_valid_after(now + timedelta(minutes=10))
            .add_extension(x509.SubjectAlternativeName([x509.DNSName(host)]), critical=False)
            .sign(key, hashes.SHA256()))
    pem = tmp / "cert.pem"
    pem.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    private = tmp / "key.pem"
    private.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                          serialization.NoEncryption()))
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(pem, private)
    private.unlink()
    hosts = tmp / "hosts"
    hosts.write_text(f"127.0.0.1 {host}\n", encoding="ascii")
    trust = tmp / "trust.p12"
    subprocess.run(["keytool", "-importcert", "-noprompt", "-file", str(pem), "-storetype", "PKCS12",
                    "-keystore", str(trust), "-storepass", "synthetic"], check=True, timeout=15)
    # JDK HttpURLConnection restricts Origin by default. Android sets it directly.
    flags = [f"-Djdk.net.hosts.file={hosts}", "-Dsun.net.http.allowRestrictedHeaders=true",
             "-Djava.net.useSystemProxies=false", f"-Dhttp.nonProxyHosts={host}"]
    trusted = [f"-Djavax.net.ssl.trustStore={trust}", "-Djavax.net.ssl.trustStorePassword=synthetic"]
    device = fixture.key.private_bytes(serialization.Encoding.DER, serialization.PrivateFormat.PKCS8,
                                       serialization.NoEncryption())
    seed = dict(test=lab.b64(device), now=fixture.now, pairing=fixture.app.pairing,
                certificateChain=list(map(lab.b64, fixture.chain)), devicePublicKey=lab.spki(fixture.key))

    def application(env, respond):
        # The throwaway attestation certificate already includes this challenge.
        if env["PATH_INFO"] == "/native/start":
            with patch("native.secrets.token_urlsafe", side_effect=[secrets.token_urlsafe(32), fixture.challenge]):
                return fixture.app(env, respond)
        return fixture.app(env, respond)

    with make_server("127.0.0.1", 8765, application, handler_class=LoopbackHandler) as server:
        server.socket = ctx.wrap_socket(server.socket, server_side=True)
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            subprocess.run([command[0], *flags, *command[1:], "--untrusted"], timeout=20, check=True)
            fixture.assertFalse(fixture.app.counters)
            subprocess.run([command[0], *flags, *trusted, *command[1:]], input=json.dumps(seed)+"\n",
                           encoding="utf-8", timeout=45, check=True)
        finally:
            server.shutdown()
            worker.join()
    fixture.assertEqual(fixture.app.counters["/native/notice", 403], 1)
    fixture.assertEqual(fixture.app.counters["/native/withdraw", 200], 1)


def check(client, framework, https=False):
    with framework.open("rb") as jar:
        if hashlib.file_digest(jar, "sha256").hexdigest() != FRAMEWORK_SHA256:
            raise ValueError("Unexpected Android framework JAR")
    lab.NOW = test_enrollment_policy.NOW = int(time.time())
    fixture = lab.AndroidEnrollmentTests()
    try:
        with tempfile.TemporaryDirectory() as tmp:
            classes = client / "build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
            cp = os.pathsep.join(map(str, (tmp, classes, framework)))
            subprocess.run(["javac", "-cp", cp, "-d", tmp, str(SOURCE)], check=True)
            command = ["java", "-cp", cp, "se.folkidentitet.tjipp.Interop", tmp]
            if https:
                with patch("profile_worker.thumbnail", return_value=b"\xff\xd8synthetic thumbnail\xff\xd9"):
                    return https_check(fixture, Path(tmp), command)
            fixture.setUp()
            with subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                  text=True, encoding="utf-8") as process:
                # The ephemeral synthetic test key exists only in the two test processes.
                key = fixture.key.private_bytes(serialization.Encoding.DER, serialization.PrivateFormat.PKCS8,
                                                serialization.NoEncryption())
                seed = fixture.registration | dict(test=lab.b64(key), now=fixture.now,
                    challenge=fixture.native.pending[fixture.ident]["challenge"])
                print(json.dumps(seed), file=process.stdin, flush=True)
                with patch("profile_worker.thumbnail", return_value=b"\xff\xd8synthetic thumbnail\xff\xd9"):
                    for line in process.stdout:
                        message = json.loads(line)
                        if message.get("control") == "activate":
                            credential = message["credential"]
                            fixture.wallet.activate(credential, "interop-decision")
                            reply = {"login": fixture.wallet.start_request(credential)["id"],
                                     "sign": fixture.wallet.federation_start("interop", "https://sp.example.test",
                                                                             "Jag godkänner avtalet.", "pin")["id"]}
                        else:
                            status, body = fixture.app.dispatch(fixture.request(message["path"], message["request"]))
                            reply = {"status": status, "body": body}
                        print(json.dumps(reply), file=process.stdin, flush=True)
                if process.wait(timeout=15):
                    raise RuntimeError("Client rejected the Android transaction")
    finally:
        fixture.doCleanups()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("client", type=Path, help="Compiled android directory")
    parser.add_argument("framework", type=Path, help="Uninstrumented Robolectric Android 15 JAR")
    parser.add_argument("--https", action="store_true", help="Exercise Api over TLS on loopback port 8765")
    args = parser.parse_args()
    check(args.client, args.framework, args.https)
    if not args.https:
        # Exercise the same signed holder lifecycle with no stored portrait.
        card = lab.synthetic_document()
        card.identity.update(documentType="SWEDISH_NATIONAL_ID", issuingState="SWE",
                             nationality="SWE", documentNumber="XA0000002")
        with patch.object(lab, "synthetic_document", return_value=card):
            check(args.client, args.framework)
