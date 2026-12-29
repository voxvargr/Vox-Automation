import contextlib
from datetime import datetime
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from pathlib import Path
import tempfile
import threading
import unittest
from unittest.mock import patch

from vox_call_worker.common import WorkerError
from vox_call_worker.pipeline import _summary_request


class SummaryDiagnosticsTests(unittest.TestCase):
    """Synthetic loopback LM responses/logs only; no installed runtime/model work."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.status = 500
        self.body = b'{}'
        self.requests = []
        self.on_request = None
        owner = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                owner.requests.append(json.loads(self.rfile.read(int(self.headers['Content-Length']))))
                if owner.on_request:
                    owner.on_request()
                self.send_response(owner.status)
                self.send_header('Content-Type', 'application/json')
                self.send_header('Content-Length', str(len(owner.body)))
                self.end_headers()
                with contextlib.suppress(BrokenPipeError, ConnectionResetError):
                    self.wfile.write(owner.body)

            def log_message(self, *_):
                pass

        self.server = HTTPServer(('127.0.0.1', 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.logs = self.root / 'server-logs'
        moment = datetime.now()
        self.log = self.logs / moment.strftime('%Y-%m') / (moment.strftime('%Y-%m-%d') + '.1.log')
        self.log.parent.mkdir(parents=True)
        self.log.write_bytes(b'')
        self.model_path = r'F:\models\fixture\model.gguf'
        self.index = self.root / 'index.json'
        self.index.write_text(json.dumps({'models': [
            {'defaultIdentifier': 'summary-fixture', 'entryPoint': {'absPath': self.model_path}}
        ]}), encoding='utf-8')
        self.config = {
            'lmstudio_url': f'http://127.0.0.1:{self.server.server_port}/v1/chat/completions',
            'summary_model': 'summary-fixture', 'summary_timeout_seconds': 2,
            'model_index_path': str(self.index), 'lmstudio_log_dir': str(self.logs),
        }

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=3)
        self.temp.cleanup()

    def append_log(self, body):
        with self.log.open('ab') as stream:
            stream.write((datetime.now().strftime('[%Y-%m-%d %H:%M:%S]') + '[DEBUG] ' + body + '\n').encode())

    def append_warning(self, path=None):
        self.append_log('Received request: POST to /v1/chat/completions with body [Sensitive]')
        self.append_log("0.1 I srv load_model: loading model '" + (path or self.model_path) + "'")
        self.append_log('0.2 W common_fit_params: failed to fit params to free device memory: n_gpu_layers already set by user to 18, abort')

    def test_real_http_500_memory_error_is_readable_without_raw_text(self):
        self.body = json.dumps({'error': {'message': r'CUDA out of memory at C:\private\call.oga. transcript secret'}}).encode()
        with self.assertRaises(WorkerError) as raised:
            _summary_request(self.config, 'fixture transcript')
        value = raised.exception.diagnostic
        self.assertEqual(('model_out_of_memory', 'rejected', 'summary-fixture'),
                         (value['code'], value['runtime_state'], value['model']))
        self.assertNotIn('private', json.dumps(value))
        self.assertNotIn('transcript secret', json.dumps(value))
        self.assertEqual(1, len(self.requests))
        self.assertFalse(self.requests[0]['stream'])

    def test_http_200_error_envelope_is_not_accepted_as_summary(self):
        self.status = 200
        self.body = b'{"error":{"message":"Failed to load model"}}'
        with self.assertRaises(WorkerError) as raised:
            _summary_request(self.config, 'fixture')
        self.assertEqual('model_load_failed', raised.exception.diagnostic['code'])
        self.assertEqual('rejected', raised.exception.diagnostic['runtime_state'])

    def test_oversized_error_body_remains_generic_and_bounded(self):
        self.body = json.dumps({'error': {'message': 'x' * 70000 + ' CUDA out of memory'}}).encode()
        with self.assertRaises(WorkerError) as raised:
            _summary_request(self.config, 'fixture')
        self.assertEqual('lmstudio_request_failed', raised.exception.diagnostic['code'])
        self.assertLess(len(json.dumps(raised.exception.diagnostic)), 1000)

    def test_timeout_keeps_uncertainty_and_uses_new_exact_model_warning(self):
        def timeout(*_args, **_kwargs):
            self.append_warning()
            raise TimeoutError('private socket detail')

        with patch('vox_call_worker.pipeline.urllib.request.urlopen', side_effect=timeout):
            with self.assertRaises(WorkerError) as raised:
                _summary_request(self.config, 'fixture')
        value = raised.exception.diagnostic
        self.assertEqual(('model_memory_fit_failed', 'warning', 'unconfirmed', 'runtime_log'),
                         (value['code'], value['severity'], value['runtime_state'], value['evidence']))
        self.assertNotIn(self.model_path, json.dumps(value))

    def test_historic_or_different_model_warning_does_not_explain_timeout(self):
        self.append_warning()

        def timeout(*_args, **_kwargs):
            self.append_warning(r'F:\models\unrelated.gguf')
            raise TimeoutError('private socket detail')

        with patch('vox_call_worker.pipeline.urllib.request.urlopen', side_effect=timeout):
            with self.assertRaises(WorkerError) as raised:
                _summary_request(self.config, 'fixture')
        self.assertEqual(('model_timeout', 'unconfirmed'),
                         (raised.exception.diagnostic['code'], raised.exception.diagnostic['runtime_state']))

    def test_success_retains_only_recognized_scoped_warning(self):
        self.status = 200
        self.body = b'{"choices":[{"message":{"content":"faithful summary"}}]}'
        self.on_request = self.append_warning
        values = []
        self.assertEqual('faithful summary', _summary_request(self.config, 'fixture', diagnostic_callback=values.append))
        self.assertEqual(1, len(values))
        self.assertEqual(('model_memory_fit_failed', 'completed'),
                         (values[0]['code'], values[0]['runtime_state']))

    def test_unreadable_catalog_and_logs_do_not_fail_valid_summary(self):
        self.status = 200
        self.body = b'{"choices":[{"message":{"content":"faithful summary"}}]}'
        self.index.write_text('not JSON', encoding='utf-8')
        self.config['lmstudio_log_dir'] = str(self.root / 'absent')
        self.assertEqual('faithful summary', _summary_request(self.config, 'fixture'))

    def test_deeply_nested_error_body_and_catalog_do_not_escape_safe_boundary(self):
        nested = b'[' * 2000 + b'0' + b']' * 2000
        self.body = nested
        with self.assertRaises(WorkerError) as raised:
            _summary_request(self.config, 'fixture')
        self.assertEqual('lmstudio_request_failed', raised.exception.diagnostic['code'])
        self.index.write_bytes(nested)
        self.status = 200
        self.body = b'{"choices":[{"message":{"content":"faithful summary"}}]}'
        self.assertEqual('faithful summary', _summary_request(self.config, 'fixture'))


if __name__ == '__main__':
    unittest.main()
