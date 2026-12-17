"""Exercise the public client over TLS against the real synthetic mdoc chain.

Set FOLK_IDP_PATH to the checked-out public integration revision. The test uses
software keys, an in-process WSGI host and a synthetic issuer, not a vendor
gateway, Apple provider, OpenID4VCI server or an independent implementation.
"""
import importlib.util
import json
import os
from pathlib import Path
import ssl
import subprocess
import sys
import tempfile
import threading
import unittest
from wsgiref.simple_server import WSGIRequestHandler, make_server

from age_dc_backend import MdocDcBackend
from age_gateway import AgeGateway, Sites
from age_http import AgeApplication
from test_age_gateway import KEY_A, KEY_B, site
from test_age_dc_backend import holder


class Handler(WSGIRequestHandler):
    def get_environ(self):
        return super().get_environ() | {'HTTPS': 'on'}

    def log_message(self, *args):
        pass


class MunicipalHTTPS(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        root = os.environ.get('FOLK_IDP_PATH')
        if not root:
            raise RuntimeError('FOLK_IDP_PATH is required; this test must not silently skip')
        root = Path(root).resolve()
        spec = importlib.util.spec_from_file_location('municipal_age_client', root / 'tools/age_client.py')
        cls.client_module = importlib.util.module_from_spec(spec)
        sys.modules[spec.name] = cls.client_module
        spec.loader.exec_module(cls.client_module)
        cls.contract = json.loads((root / 'openapi/age-verification.json').read_text())
        cls.adult = holder({'operation': 'fixture', 'ageOver18': True})
        cls.temp = tempfile.TemporaryDirectory(prefix='tjipp-municipal-tls-')
        directory = Path(cls.temp.name)
        cls.cert, key = directory / 'cert.pem', directory / 'key.pem'
        subprocess.run(['openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1',
                        '-subj', '/CN=localhost', '-addext', 'subjectAltName=IP:127.0.0.1',
                        '-keyout', str(key), '-out', str(cls.cert)], check=True, timeout=20,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        cls.context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        cls.context.load_cert_chain(str(cls.cert), str(key))

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def setUp(self):
        self.now = 0
        self.gateway = AgeGateway(Sites([site('a', KEY_A), site('b', KEY_B)]),
                                  MdocDcBackend(self.adult['pem']), clock=lambda: self.now)
        self.server = make_server('127.0.0.1', 0, lambda e, s: [], handler_class=Handler)
        self.host = f'127.0.0.1:{self.server.server_port}'
        app = AgeApplication(self.gateway, self.host)
        self.calls = []
        def recording(environ, start_response):
            self.calls.append(environ['PATH_INFO'])
            return app(environ, start_response)
        self.server.set_app(recording)
        self.server.socket = self.context.wrap_socket(self.server.socket, server_side=True)
        self.thread = threading.Thread(target=lambda: self.server.serve_forever(poll_interval=0.05), daemon=True)
        self.thread.start()
        self.client = self.client_module.AgeClient('https://' + self.host, 'a', KEY_A,
                                                  'https://a.example', ca_file=str(self.cert))

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=5)

    def proof(self, session, origin='https://a.example'):
        return holder({'operation': 'present', **self.adult,
                       'request': session.presentation['requests'][0]['data'],
                       'browserOrigin': origin, 'approvedOrigin': origin})

    def test_tls_crypto_all_five_contract_operations_and_replay(self):
        session = self.client.start()
        self.assertEqual('PENDING', self.client.poll(session))
        self.assertEqual('VERIFIED', self.client.complete(session, self.proof(session)))
        self.assertTrue(self.client.consume(session))
        with self.assertRaises(self.client_module.AgeClientError):
            self.client.consume(session)
        cancelled = self.client.start()
        self.assertEqual('CANCELLED', self.client.cancel(cancelled))
        with self.assertRaises(self.client_module.AgeClientError):
            self.client.consume(cancelled)
        self.assertEqual(set(self.contract['paths']), set(self.calls))

    def test_another_site_cannot_consume_approval(self):
        session = self.client.start()
        self.assertEqual('VERIFIED', self.client.complete(session, self.proof(session)))
        other = self.client_module.AgeClient('https://' + self.host, 'b', KEY_B,
                                             'https://b.example', ca_file=str(self.cert))
        with self.assertRaises(self.client_module.AgeClientError):
            other.consume(session)
        self.assertTrue(self.client.consume(session))

    def test_wrong_origin_and_browser_verdict_do_not_approve(self):
        for proof in [lambda s: self.proof(s, 'https://b.example'), lambda s: {'age_over_18': True}]:
            session = self.client.start()
            self.assertEqual('FAILED', self.client.complete(session, proof(session)))
            with self.assertRaises(self.client_module.AgeClientError):
                self.client.consume(session)

    def test_expired_approval_cannot_be_consumed(self):
        session = self.client.start()
        self.assertEqual('VERIFIED', self.client.complete(session, self.proof(session)))
        self.now = self.gateway.TTL
        self.assertEqual('EXPIRED', self.client.poll(session))
        with self.assertRaises(self.client_module.AgeClientError):
            self.client.consume(session)

    def test_untrusted_tls_certificate_stops_request(self):
        client = self.client_module.AgeClient('https://' + self.host, 'a', KEY_A, 'https://a.example')
        with self.assertRaises(self.client_module.AgeClientError):
            client.start()
        self.assertEqual([], self.calls)


if __name__ == '__main__':
    unittest.main()
