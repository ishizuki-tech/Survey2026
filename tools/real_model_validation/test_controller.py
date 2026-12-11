"""Host-only checks; no real ADB process is started."""
import copy
import io
import zipfile
from pathlib import Path
import subprocess
import tempfile
import unittest
import os
from unittest.mock import patch

import controller as c


class ControllerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.m = c.load(Path(__file__).with_name('example.json'))

    def approved(self):
        self.m['approved'] = True
        self.m['device_authorization'] = {'dedicated_device': True, 'serial': self.m['serial'],
                                          'device_id': 'known-test-device', 'mode': 'bootstrap'}
        for artifact in self.m['artifacts'].values():
            artifact['sha256'] = 'a' * 64
        self.apks = {}
        for arm in self.m['arms']:
            config = ('config-' + arm['name']).encode()
            content = io.BytesIO()
            with zipfile.ZipFile(content, 'w') as apk:
                apk.writestr(arm['artifacts']['config']['path'], config)
            self.apks[arm['name']] = content.getvalue()
            arm['artifacts']['apk']['sha256'] = c.digest(content.getvalue())
            arm['artifacts']['test_apk']['sha256'] = c.digest(arm['name'].encode())
            arm['artifacts']['config']['sha256'] = c.digest(config)
        return self.m

    def operate(self, execute=True):
        return c.operate(self.m, self.root / 'evidence', execute, self.root / 'state')

    def responses(self, processes=b'NAME\ninit\n', checksum=None, arm='A0'):
        return [subprocess.CompletedProcess([], 0, out, b'') for out in [
            b'device\n', processes,
            b'package:/data/app/test/base.apk\n', self.apks[arm] if checksum is None else checksum,
            b'package:/data/app/test/base.apk\n', arm.encode(),
            b'a' * 64 + b'  files/models/illustrative.litertlm\n',
            b'ISSUE98_RUNTIME REUSED terminal-cleanup CONFIRMED\n',
        ]]

    @patch.object(c.subprocess, 'run')
    def test_scripted_runtime_read_uses_shell_v2_and_one_quoting_layer(self, run):
        script = 'test -r files && test -x files || exit 45; cat files/issue98-runtime.txt'
        raw = b'ISSUE98_RUNTIME CONFIRMED native-terminal\n'
        run.return_value = subprocess.CompletedProcess([], 0, raw, b'')
        evidence = c.Evidence(self.root / 'diagnostic', self.m)
        result = evidence.adb(self.m, 'exec-out', 'run-as', self.m['package'], 'sh', '-c', script, optional=True)
        argv = run.call_args.args[0]
        self.assertEqual(argv[:5], ['adb', '-s', self.m['serial'], 'shell', '-T'])
        self.assertEqual(c.shlex.split(argv[5]), ['run-as', self.m['package'], 'sh', '-c', script])
        self.assertEqual(result.encode(), raw)
        self.assertEqual((evidence.path / '0.stdout').read_bytes(), raw)
        self.assertLessEqual(run.call_args.kwargs['timeout'], 30)

    @patch.object(c.subprocess, 'run')
    def test_ambiguous_zero_status_and_missing_status_never_authorize_absence(self, run):
        cases = [(0, b'sh: test -r files: inaccessible or not found\n', b''),
                 (0, b'run-as: package not debuggable\n', b''),
                 (0, b'', b'permission denied'),
                 (44, b'not a clean absence', b''), (44, b'', b'failed')]
        for index, (status, stdout, stderr) in enumerate(cases):
            run.return_value = subprocess.CompletedProcess([], status, stdout, stderr)
            evidence = c.Evidence(self.root / str(index), self.m)
            with self.assertRaisesRegex(c.Rejected, 'Ambiguous'):
                evidence.adb(self.m, 'exec-out', 'run-as', self.m['package'], 'sh', '-c', 'exit 44', optional=True)
            self.assertEqual((evidence.path / '0.stdout').read_bytes(), stdout)
            self.assertEqual(c.load(evidence.path / '0.returncode.json'), status)

    @patch.object(c.subprocess, 'run')
    def test_remote_permission_failure_stays_failure_and_clean_absence_is_optional(self, run):
        for index, (status, optional) in enumerate(((45, True), (44, False), (44, True))):
            run.return_value = subprocess.CompletedProcess([], status, b'', b'')
            evidence = c.Evidence(self.root / str(index), self.m)
            args = (self.m, 'exec-out', 'run-as', self.m['package'], 'sh', '-c', 'exit ' + str(status))
            if status == 44 and optional:
                self.assertIsNone(evidence.adb(*args, optional=True))
            else:
                with self.assertRaises(c.Rejected): evidence.adb(*args, optional=optional)

    def test_plan_example(self):
        self.assertEqual(c.validate(self.m), {'eval': 10, 'followup': 8})
        self.assertFalse(self.m['approved'])

    def test_invalid_manifests(self):
        changes = [
            ('serial', ''), ('serial', 'x;reboot'), ('approved', 1), ('version', True),
            ('timeout_seconds', 0), ('timeout_seconds', 901), ('retries', 1),
            ('package', 'com.negi.survey'), ('unexpected', True),
            ('expected_source_commit', ''), ('expected_source_commit', 'main'),
            ('budget', {'eval': 11, 'followup': 8}),
            ('budget', {'eval': 10, 'followup': 7}),
            ('budget', {'eval': True, 'followup': 8}),
        ]
        for key, value in changes:
            with self.subTest(key=key, value=value):
                manifest = copy.deepcopy(self.m)
                manifest[key] = value
                with self.assertRaises(c.Rejected):
                    c.validate(manifest)

    def test_invalid_arms_and_artifacts(self):
        for value in (True, float('nan'), float('inf'), -1, 3):
            self.m['arms'][0]['eval_temperature'] = value
            with self.assertRaises(c.Rejected):
                c.validate(self.m)
        self.setUp_manifest()
        self.m['arms'][0]['fixtures']['PARTIAL'] = 3
        with self.assertRaises(c.Rejected):
            c.validate(self.m)
        self.setUp_manifest()
        self.m['artifacts']['model']['path'] = 'files/../survey.json'
        with self.assertRaises(c.Rejected):
            c.validate(self.m)
        self.setUp_manifest()
        self.m['arms'][0]['artifacts']['apk']['sha256'] = 'unknown'
        with self.assertRaises(c.Rejected):
            c.validate(self.m)

    def setUp_manifest(self):
        self.m = c.load(Path(__file__).with_name('example.json'))

    def test_duplicate_json_rejected(self):
        path = self.root / 'duplicate.json'
        path.write_text('{"serial":"x","serial":"y"}')
        with self.assertRaises(c.Rejected):
            c.load(path)

    @patch.object(c.subprocess, 'run')
    def test_illustration_never_calls_adb(self, run):
        with self.assertRaisesRegex(c.Rejected, 'Illustrative'):
            self.operate()
        run.assert_not_called()

    @patch.object(c.subprocess, 'run')
    def test_placeholder_rejected(self, run):
        self.m['approved'] = True
        with self.assertRaisesRegex(c.Rejected, 'Placeholder'):
            self.operate()
        run.assert_not_called()

    def test_concurrent_device_exclusion(self):
        with c.device_lock('serial', self.root):
            with self.assertRaisesRegex(c.Rejected, 'Concurrent'):
                with c.device_lock('serial', self.root):
                    self.fail('Lock admitted concurrent controller')
        with c.device_lock('serial', self.root):
            pass

    @patch.object(c.subprocess, 'run')
    def test_active_and_unknown_ownership(self, run):
        self.approved()
        for name in (b'com.negi.survey', b'com.negi.survey.local.issue98:worker'):
            with self.subTest(name=name):
                evidence = c.Evidence(self.root / name.decode().replace(':', '_'), self.m)
                run.side_effect = self.responses(processes=b'NAME\n' + name + b'\n')
                with self.assertRaisesRegex(c.Rejected, 'Active Survey'):
                    c.probe(self.m, evidence, self.m['arms'][0])
        run.side_effect = self.responses()
        with self.assertRaisesRegex(c.Rejected, 'Missing/unsafe local record'):
            self.operate()
        self.assertEqual(c.verify(self.root / 'evidence')['execution'], 'BLOCKED')
        # A retained historical cleanup suffix cannot authorize a launch.
        self.assertFalse(any('instrument' in call.args[0] for call in run.call_args_list))

    @patch.object(c.subprocess, 'run')
    def test_artifact_mismatch(self, run):
        self.approved()
        run.side_effect = self.responses(checksum=b'b' * 64)
        with self.assertRaisesRegex(c.Rejected, 'Artifact mismatch'):
            self.operate()
        self.assertEqual(run.call_count, 4)

    @patch.object(c.subprocess, 'run')
    def test_timeout_no_new_unsafe_state_and_existing_state_blocks(self, run):
        self.approved()
        run.side_effect = subprocess.TimeoutExpired(['adb'], 1, output=b'partial', stderr=b'error')
        with self.assertRaisesRegex(c.Rejected, 'timeout'):
            self.operate()
        self.assertEqual((self.root / 'evidence/0.stdout').read_bytes(), b'partial')
        self.assertEqual(c.verify(self.root / 'evidence')['native_cleanup'], 'UNVERIFIED')
        state = self.root / 'state' / (c.digest(self.m['serial'].encode()) + '.unsafe.json')
        self.assertFalse(state.exists())
        c.save(state, b'previous unresolved device operation')
        calls = run.call_count
        with self.assertRaisesRegex(c.Rejected, 'Persistent unsafe'):
            c.operate(self.m, self.root / 'second', True, self.root / 'state')
        self.assertEqual(run.call_count, calls)

    @patch.object(c.subprocess, 'run')
    def test_preflight_only_read_commands_and_no_unsafe_state(self, run):
        self.approved()
        run.side_effect = self.responses()
        result = self.operate(execute=False)
        self.assertEqual(result['diagnostics'], 'VERIFIED')
        self.assertEqual(result['execution'], 'BLOCKED')
        self.assertEqual(result['ownership'], 'UNKNOWN')
        self.assertEqual(result['gpu_isolation'], 'UNVERIFIED')
        self.assertFalse(list((self.root / 'state').glob('*.unsafe.json')))
        for call in run.call_args_list:
            argv = call.args[0]
            self.assertEqual(argv[:3], ['adb', '-s', self.m['serial']])
            self.assertFalse(set(argv) & {'instrument', 'force-stop', 'clear', 'uninstall', 'reboot'})
            self.assertLessEqual(call.kwargs['timeout'], 30)

    @patch.object(c.subprocess, 'run')
    def test_nonzero_and_missing_runtime_fail_closed(self, run):
        self.approved()
        responses = self.responses()
        responses[-1] = subprocess.CompletedProcess([], 1, b'', b'missing runtime')
        run.side_effect = responses
        with self.assertRaisesRegex(c.Rejected, 'ADB read failed'):
            self.operate()
        self.assertEqual(c.verify(self.root / 'evidence')['execution'], 'BLOCKED')

    @patch.object(c.subprocess, 'run')
    def test_read_only_failures_and_run_rejection_never_poison_state(self, run):
        self.approved()
        for index, (execute, responses) in enumerate([
            (False, self.responses(processes=b'com.negi.survey\n')),
            (False, self.responses(checksum=b'wrong APK')),
            (True, self.responses()),
        ]):
            run.side_effect = responses
            with self.assertRaises(c.Rejected):
                c.operate(self.m, self.root / str(index), execute, self.root / 'state')
            self.assertFalse(list((self.root / 'state').glob('*.unsafe.json')))
        run.side_effect = self.responses()
        result = c.operate(self.m, self.root / 'retry', False, self.root / 'state')
        self.assertEqual(result['diagnostics'], 'VERIFIED')

    @patch.object(c.subprocess, 'run')
    def test_separate_arm_artifacts_and_source_evidence(self, run):
        self.approved()
        for arm in ('A0', 'A2'):
            run.side_effect = self.responses(arm=arm)
            path = self.root / arm
            result = c.operate(self.m, path, False, self.root / 'state', arm)
            self.assertEqual(result['arm'], arm)
            self.assertEqual(result['diagnostics'], 'VERIFIED')
            self.assertEqual(c.load(path / 'source.json'), {
                'expected_source_commit': self.m['expected_source_commit'],
                'verification': 'DECLARED_ONLY'})
        run.side_effect = self.responses(arm='A0')
        with self.assertRaisesRegex(c.Rejected, 'Artifact mismatch: apk'):
            c.operate(self.m, self.root / 'wrong-arm', False, self.root / 'state', 'A2')

    @patch.object(c.subprocess, 'run')
    def test_config_and_test_apk_mismatch(self, run):
        self.approved()
        for role in ('config', 'test_apk'):
            manifest = copy.deepcopy(self.m)
            manifest['arms'][0]['artifacts'][role]['sha256'] = 'b' * 64
            run.side_effect = self.responses()
            with self.assertRaisesRegex(c.Rejected, 'Artifact mismatch: ' + role):
                c.operate(manifest, self.root / role, False, self.root / 'state')

    def test_source_evidence_consistency(self):
        path = self.bundle()
        (path / 'source.json').write_bytes(c.encode({
            'expected_source_commit': 'b' * 40, 'verification': 'DECLARED_ONLY'}))
        (path / 'checksums.json').write_bytes(c.encode({
            p.name: c.digest(p.read_bytes()) for p in path.iterdir() if p.name != 'checksums.json'
        }))
        with self.assertRaisesRegex(c.Rejected, 'Source identity mismatch'):
            c.verify(path)

    @patch.object(c.subprocess, 'run')
    def test_cli_diagnostics_success_does_not_admit_execution(self, run):
        self.approved()
        manifest = self.root / 'approved.json'
        manifest.write_bytes(c.encode(self.m))
        for command, expected in [('preflight', 0), ('run', 2)]:
            run.side_effect = self.responses()
            argv = ['controller.py', command, str(manifest), '--arm', 'A0',
                    '--output', str(self.root / command)]
            # Inject a temporary lock root without touching real host state.
            original = c.operate
            def temporary_operate(m, output, execute=False, arm_name='A0'):
                return original(m, output, execute, self.root / 'state', arm_name)
            with patch.object(c, 'operate', side_effect=temporary_operate), \
                    patch.object(c.sys, 'argv', argv), \
                    patch.object(c.sys, 'stdout', io.StringIO()), \
                    patch.object(c.sys, 'stderr', io.StringIO()):
                self.assertEqual(c.main(), expected)
            self.assertFalse(list((self.root / 'state').glob('*.unsafe.json')))

    def integration_manifest(self):
        self.m['artifacts']['model']['path'] = 'files/models/gemma-3n-E4B-it-int4.litertlm'
        for arm in self.m['arms']:
            arm['artifacts']['config']['path'] = 'assets/survey_config_sw_10.yaml'
            arm['fixtures'] = {'PARTIAL': 2, 'UNHELPFUL': 0, 'COMPLETE': 0}
            arm['fixture_order'] = ['PARTIAL', 'PARTIAL']
        self.approved()
        self.instrumented = 0
        self.runtime = None
        self.results = b''

    def result_row(self, category='PARTIAL', generated=True):
        expected = 'ACHIEVED' if category == 'COMPLETE' else 'GENERATE'
        decision = 'GENERATE' if generated else 'ACHIEVED'
        return {
            'schemaVersion': 2, 'runId': 'test-run', 'fixtureId': 'Q13_' + category,
            'nodeId': 'Q13', 'category': category, 'iteration': 1,
            'questionText': 'Allocation?', 'initialAnswer': 'Fixture answer',
            'semanticUnresolvedTarget': 'Allocation criterion', 'suppliedInformation': 'Fixture context',
            'expectedPolicyDecision': expected, 'expectedDecisionMatch': decision == expected,
            'expectedMissingIds': None, 'requiredMissingIds': [], 'allowedMissingIds': None,
            'rawEval': c.json.dumps({'score': 45 if generated else 93,
                                    'missing_points': ['criterion'] if generated else [],
                                    'followup_needed': generated}),
            'runtime': {'strictRuntime': True, 'constrainedEval': False,
                        'configAsset': 'survey_config_sw_10.yaml', 'top_k': 64, 'top_p': 0.95,
                        'temperature': 1.0, 'eval_temperature': 1.0, 'followup_temperature': 1.0,
                        'max_tokens': 4096},
            'rawMissingIds': ['criterion'] if generated else [], 'score': 45 if generated else 93,
            'followupNeeded': generated, 'productionParseSuccess': True,
            'productionPolicyDecision': decision, 'canonicalMissingPoints': ['criterion'] if generated else [],
            'expectedMissingIdsMatch': None, 'requiredMissingIdsMatch': None, 'allowedMissingIdsMatch': None,
            'followupReasksSuppliedInformation': None, 'deterministicExpectationMatch': None,
            'rawFollowup': 'Ni kigezo gani?' if generated else None,
            'productionFollowupPolicyAccepted': generated, 'followupAccepted': generated,
            'acceptedFollowup': 'Ni kigezo gani?' if generated else None,
            'expectedFollowup': category != 'COMPLETE',
            'followupBehaviorMatch': generated == (category != 'COMPLETE'),
            'unnecessaryFollowup': generated and category == 'COMPLETE',
            'unexpectedNoFollowup': not generated and category != 'COMPLETE',
            'evalTimedOut': False, 'followupTimedOut': False, 'evalError': None, 'followupError': None,
            'evalObservedElapsedMs': 1, 'followupObservedElapsedMs': 2 if generated else None,
            'overallElapsedMs': 3, 'composerRole': 'FOLLOWUP' if generated else 'MAIN',
            'classification': 'SEMANTIC_REVIEW' if generated else 'EXPECTATION_MISMATCH',
            'expectedLanguage': 'sw', 'languageReviewStatus': 'REVIEW' if generated else 'NOT_APPLICABLE',
            'languageReviewNote': 'Test evidence',
        }

    def technical_evidence(self):
        return {
            'serial': self.m['serial'], 'device_id': 'known-test-device', 'boot_id': 'test-boot',
            'manifest_sha256': c.digest(c.encode(self.m)), 'arm': 'A0',
            'managed_runtime_reservation': True, 'retain_on_uncertainty': True, 'reservation_id': 'test-lease',
            'operator_confirmations': {'respondent_data_protected': True, 'pending_uploads_protected': True,
                                       'safe_initial_Survey_state': True},
            'operating_assumptions': c.LOCAL_ASSUMPTIONS, 'runtime_basis': 'initial_operator_qualification',
            'valid_until': c.time.time() + 10000,
            'build_provenance': c.build_binding(self.m, self.m['arms'][0]),
            'runtime_sha256': c.digest(self.runtime.encode()) if self.runtime is not None else None,
            'history': 'PRISTINE' if self.instrumented == 0 else 'COMPLETE',
            'last_run_id': getattr(self, 'last_run_id', None), 'initial_state_operator_confirmed': True,
        }

    def fake_integration_adb(self, mode='success'):
        def run(argv, **kwargs):
            args = argv[3:]
            if args[:2] == ['shell', '-T']:
                args = ['exec-out', *c.shlex.split(args[2])]
            if args == ['get-state']:
                output = b'device\n'
            elif args[:3] == ['shell', 'ps', '-A']:
                output = b'NAME\ninit\n'
            elif args[:3] == ['shell', 'pm', 'path']:
                role = 'test' if args[-1].endswith('.test') else 'app'
                output = ('package:/data/app/' + role + '/base.apk\n').encode()
            elif args[:2] == ['exec-out', 'cat']:
                output = b'A0' if '/test/' in args[-1] else self.apks['A0']
            elif 'sha256sum' in args:
                output = b'a' * 64 + b'  model\n'
            elif 'test' in args:
                output = b''
            elif args[:3] == ['shell', 'am', 'instrument']:
                # Every mutation starts with durable state and previous-unit verification.
                state = next((self.root / 'state').glob('*.unsafe.json'))
                output_dir = Path(c.load(state)['evidence'])
                self.assertEqual(len(list(output_dir.glob('*.verified.json'))), self.instrumented)
                run_id = args[args.index('RESULT_RUN_ID') + 1]
                self.assertEqual(c.load(state)['run_id'], run_id)
                self.assertEqual(args[args.index('STRICT_BUDGET_MODE') + 1], 'repository-requests')
                self.assertEqual(args[args.index('STRICT_EVAL_LIMIT') + 1], '1')
                self.assertEqual(kwargs['timeout'], self.m['timeout_seconds'])
                self.instrumented += 1
                self.last_run_id = run_id
                self.assertEqual(args[args.index('STRICT_EXPECTED_EVAL_TEMPERATURE') + 1], '1.0')
                self.assertEqual(args[args.index('STRICT_EXPECTED_FOLLOWUP_TEMPERATURE') + 1], '1.0')
                fixture = args[args.index('FIXTURE_IDS') + 1]
                limit = int(args[args.index('STRICT_FOLLOWUP_LIMIT') + 1])
                generated = limit == 1 and mode not in ('zero-followup', 'result-failure', 'contradictory')
                events = [f'BUDGET unit=repository-requests eval=1 followup={limit}',
                          'BEGIN gpu-initialization fallback=PROHIBITED',
                          'CONFIRMED gpu-initialization fallback=PROHIBITED']
                for index, phase in enumerate(('EVAL', 'FOLLOWUP') if generated else ('EVAL',), 1):
                    temperature = self.m['arms'][0][phase.lower() + '_temperature']
                    events += [f'BEGIN request phase={phase} temperature={temperature}',
                               f'RESERVED request requestId={index} phase={phase} eval=1 followup={index - 1}',
                               f'BEGIN native-terminal requestId={index} phase={phase}',
                               f'BEGIN safepoint requestId={index} phase={phase}',
                               f'CONFIRMED safepoint requestId={index} phase={phase}',
                               f'CONFIRMED native-terminal requestId={index} phase={phase}',
                               f'CONFIRMED request phase={phase} temperature={temperature}']
                events += ['BEGIN fixture ' + fixture, 'CONFIRMED fixture ' + fixture,
                           'BEGIN terminal-cleanup', 'CONFIRMED terminal-cleanup',
                           'REUSED terminal-cleanup CONFIRMED']
                if mode == 'budget':
                    events.insert(-3, 'STOP request-admission IllegalStateException: FOLLOWUP budget exhausted')
                if mode == 'cleanup':
                    events[-2] = 'UNCONFIRMED terminal-cleanup'
                if mode == 'missing':
                    events.remove('CONFIRMED safepoint requestId=1 phase=EVAL')
                if mode != 'stale':
                    self.runtime = (self.runtime or '') + ''.join('ISSUE98_RUNTIME runId=' + run_id + ' ' + e + '\n' for e in events)
                row = self.result_row(fixture[4:], generated or mode == 'contradictory')
                row['runId'] = run_id
                if mode == 'result-failure':
                    row.update(productionParseSuccess=False, productionPolicyDecision='FAILURE',
                               classification='MALFORMED_EVAL', rawEval='invalid model JSON')
                self.results = (c.json.dumps(row) + '\n').encode()
                if mode == 'timeout':
                    raise subprocess.TimeoutExpired(argv, kwargs['timeout'], output=b'partial instrumentation')
                output = b'OK (1 test)\n'
            elif 'files/issue98-runtime.txt' in args[-1]:
                if self.runtime is None:
                    return subprocess.CompletedProcess(argv, 44, b'', b'')
                output = self.runtime.encode()
            elif 'test -d files/real_model_test_results' in args[-1]:
                if self.instrumented == 0:
                    return subprocess.CompletedProcess(argv, 44, b'', b'')
                output = b''
            elif args[-1].endswith('.ndjson'):
                output = self.results
            else:
                self.fail('Unexpected mocked ADB command: ' + repr(argv))
            return subprocess.CompletedProcess(argv, 0, output, b'')
        return run

    @patch.object(c, 'device_admission_evidence')
    @patch.object(c.subprocess, 'run')
    def test_mocked_execution_verifies_each_unit_and_blocks_replay(self, run, admission):
        self.integration_manifest()
        admission.side_effect = lambda *args: self.technical_evidence()
        run.side_effect = self.fake_integration_adb()
        result = self.operate()
        self.assertEqual(result['execution'], 'SAFE_COMPLETION')
        self.assertEqual(result['native_cleanup'], 'HARNESS_CONFIRMED')
        self.assertEqual(self.instrumented, 2)
        modes = {c.load(p)['mode'] for p in (self.root / 'evidence').glob('*.admission.json')}
        self.assertEqual(modes, {'bootstrap', 'reentry'})
        self.assertEqual(admission.call_count, 2)
        self.assertFalse(list((self.root / 'state').glob('*.unsafe.json')))
        verdict = c.load(self.root / 'evidence/verdict.json')
        self.assertEqual(verdict['observed_requests'], {'eval': 2, 'followup': 2})
        with self.assertRaises(FileExistsError):
            c.operate(self.m, self.root / 'replay', True, self.root / 'state')
        self.assertEqual(self.instrumented, 2)
        # Even a rehashed stale payload must fail semantic execution verification.
        after = next((self.root / 'evidence').glob('*.after.txt'))
        after.write_text('stale')
        checksum_path = self.root / 'evidence/checksums.json'
        checksums = c.load(checksum_path)
        checksums[after.name] = c.digest(after.read_bytes())
        checksum_path.write_bytes(c.encode(checksums))
        with self.assertRaisesRegex(c.Rejected, 'Missing/stale|Stale/foreign'):
            c.verify(self.root / 'evidence')

    @patch.object(c.subprocess, 'run')
    def test_dedicated_device_admission_is_not_a_manifest_or_host_lock_claim(self, run):
        self.integration_manifest()
        run.side_effect = self.fake_integration_adb()
        with self.assertRaisesRegex(c.Rejected, 'Missing/unsafe local record'):
            self.operate()
        self.assertEqual(self.instrumented, 0)
        self.assertFalse(list((self.root / 'state').glob('*.unsafe.json')))
        self.assertFalse(list((self.root / 'state').glob('*.claim.json')))

    @patch.object(c, 'device_admission_evidence')
    @patch.object(c.subprocess, 'run')
    def test_mocked_execution_uncertainty_retains_state_and_stops(self, run, admission):
        self.integration_manifest()
        admission.side_effect = lambda *args: self.technical_evidence()
        original_root = self.root
        for mode in ('budget', 'stale', 'timeout', 'cleanup', 'missing'):
            with self.subTest(mode=mode):
                self.root = original_root / mode
                self.root.mkdir()
                self.instrumented = 0
                self.runtime = None
                run.side_effect = self.fake_integration_adb(mode)
                with self.assertRaises(c.Rejected):
                    self.operate()
                self.assertEqual(self.instrumented, 1)
                self.assertTrue(list((self.root / 'state').glob('*.unsafe.json')))
                self.assertEqual(c.verify(self.root / 'evidence')['execution'], 'BLOCKED')
                self.assertTrue(list((self.root / 'evidence').glob('*.stdout')))
                if mode != 'stale':
                    self.assertTrue(list((self.root / 'evidence').glob('*.after.txt')))
                with self.assertRaisesRegex(c.Rejected, 'Persistent unsafe'):
                    c.operate(self.m, self.root / 'next', True, self.root / 'state')
                self.assertEqual(self.instrumented, 1)
        self.root = original_root

    @patch.object(c, 'device_admission_evidence')
    @patch.object(c.subprocess, 'run')
    def test_unresolved_prior_cleanup_does_not_create_runtime_state_or_claim(self, run, admission):
        self.integration_manifest()
        self.runtime = 'ISSUE98_RUNTIME UNCONFIRMED terminal-cleanup\n'
        admission.side_effect = lambda *args: self.technical_evidence()
        run.side_effect = self.fake_integration_adb()
        with self.assertRaisesRegex(c.Rejected, 'Bootstrap requires qualified'):
            self.operate()
        self.assertEqual(self.instrumented, 0)
        self.assertFalse(list((self.root / 'state').glob('*.unsafe.json')))
        self.assertFalse(list((self.root / 'state').glob('*.claim.json')))

    @patch.object(c, 'device_admission_evidence')
    @patch.object(c.subprocess, 'run')
    def test_authorization_identity_exclusivity_provenance_and_history_gates(self, run, provider):
        self.integration_manifest()
        original_root, original_manifest = self.root, copy.deepcopy(self.m)
        cases = ('unauthorized', 'unknown', 'exclusive', 'uploads', 'quiescence', 'provenance',
                 'unsafe-initial', 'remote-interrupted', 'reentry-missing', 'expired',
                 'artifact-apk', 'artifact-test_apk', 'artifact-config', 'artifact-model', 'source')
        for case in cases:
            with self.subTest(case=case):
                self.root = original_root / case
                self.m = copy.deepcopy(original_manifest)
                if case == 'unauthorized':
                    self.m['device_authorization']['dedicated_device'] = False
                if case == 'reentry-missing':
                    self.m['device_authorization']['mode'] = 'reentry'
                def evidence(*args):
                    proof = copy.deepcopy(self.technical_evidence())
                    if case == 'unknown': proof['device_id'] = 'unknown-device'
                    if case == 'exclusive': proof['managed_runtime_reservation'] = False
                    if case == 'uploads': proof['operator_confirmations']['pending_uploads_protected'] = False
                    if case == 'quiescence': proof['runtime_basis'] = None
                    if case == 'provenance': proof['build_provenance']['local_harness'][c.HARNESS_FILES[0]] = 'b' * 64
                    if case.startswith('artifact-'):
                        proof['build_provenance']['artifacts'][case[9:]]['sha256'] = 'b' * 64
                    if case == 'source': proof['build_provenance']['source_baseline'] = 'b' * 40
                    if case == 'unsafe-initial': proof['initial_state_operator_confirmed'] = False
                    if case == 'remote-interrupted': proof['history'] = 'INTERRUPTED'
                    if case == 'expired': proof['valid_until'] = 0
                    return proof
                provider.side_effect = evidence
                run.side_effect = self.fake_integration_adb()
                with self.assertRaises(c.Rejected): self.operate()
                self.assertEqual(self.instrumented, 0)
                self.assertFalse(list((self.root / 'state').glob('*.unsafe.json')))
        self.root, self.m = original_root, original_manifest

    @patch.object(c, 'device_admission_evidence')
    @patch.object(c.subprocess, 'run')
    def test_deleted_unsafe_state_and_logs_do_not_make_interrupted_run_bootstrap(self, run, provider):
        self.integration_manifest()
        provider.side_effect = lambda *args: self.technical_evidence()
        run.side_effect = self.fake_integration_adb('timeout')
        with self.assertRaises(c.Rejected): self.operate()
        for state in (self.root / 'state').glob('*.unsafe.json'): state.unlink()
        self.runtime, self.instrumented = None, 0
        run.side_effect = self.fake_integration_adb()
        with self.assertRaisesRegex(c.Rejected, 'Interrupted execution history'):
            c.operate(self.m, self.root / 'retry-after-deletion', True, self.root / 'state')
        self.assertEqual(self.instrumented, 0)

    @patch.object(c, 'device_admission_evidence')
    @patch.object(c.subprocess, 'run')
    def test_reentry_rejects_missing_logs_or_stale_attribution(self, run, provider):
        self.integration_manifest()
        provider.side_effect = lambda *args: self.technical_evidence()
        run.side_effect = self.fake_integration_adb()
        self.operate()
        self.runtime = None
        with self.assertRaisesRegex(c.Rejected, 'Re-entry requires fresh'):
            c.operate(self.m, self.root / 'missing-log', True, self.root / 'state')
        self.runtime = 'ISSUE98_RUNTIME runId=old REUSED terminal-cleanup CONFIRMED\n'
        with self.assertRaisesRegex(c.Rejected, 'Stale or unattributable'):
            c.operate(self.m, self.root / 'stale-log', True, self.root / 'state')
        self.assertEqual(self.instrumented, 2)

    def test_unit_contract_rejects_unsupported_paths(self):
        self.integration_manifest()
        plan = c.units(self.m, self.m['arms'][0])
        self.assertEqual(len(plan), 2)
        self.m['artifacts']['model']['path'] = 'files/models/other.litertlm'
        with self.assertRaisesRegex(c.Rejected, 'Unsupported harness model'):
            c.units(self.m, self.m['arms'][0])

    def managed_setup(self, failure=None):
        self.integration_manifest()
        self.managed_repo = self.root / 'checkout'
        self.managed_repo.mkdir()
        for name in c.HARNESS_FILES:
            path = self.managed_repo / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('test source ' + name)
        config = self.managed_repo / 'app/src/main/assets/survey_config_sw_10.yaml'
        config.parent.mkdir(parents=True, exist_ok=True)
        config.write_bytes(b'config-A0')
        self.model_input = self.root / 'model.litertlm'
        self.model_input.write_bytes(b'local model input')
        self.m['artifacts']['model']['sha256'] = c.file_hash(self.model_input)
        self.managed_sources = [str(p.relative_to(self.managed_repo)) for p in self.managed_repo.rglob('*') if p.is_file()]
        self.managed_failure = failure
        self.ps_reads = 0
        self.fake_runtime_adb = self.fake_integration_adb('timeout' if failure == 'timeout' else 'success')

    def managed_subprocess(self, argv, **kwargs):
        if argv[:1] == ['git']:
            output = ((self.m['expected_source_commit'] + '\n').encode() if 'rev-parse' in argv else
                      ('\0'.join(self.managed_sources) + '\0').encode())
            return subprocess.CompletedProcess(argv, 0, output, b'')
        if argv == c.BUILD_COMMAND:
            for name, data in [('app/build/outputs/apk/debug/app-debug.apk', self.apks['A0']),
                               ('app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk', b'A0')]:
                path = self.managed_repo / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(data)
            return subprocess.CompletedProcess(argv, 0, b'BUILD SUCCESSFUL', b'')
        args = argv[3:]
        output = None
        if args == ['get-serialno']:
            output = self.m['serial'].encode()
        elif args == ['shell', 'getprop', 'ro.serialno']:
            output = b'wrong-device' if self.managed_failure == 'device' else b'known-test-device'
        elif args == ['exec-out', 'cat', '/proc/sys/kernel/random/boot_id']:
            output = ('22222222-2222-2222-2222-222222222222' if self.managed_failure == 'boot' else
                      '11111111-1111-1111-1111-111111111111').encode()
        elif args[:3] == ['shell', 'dumpsys', 'package']:
            if self.managed_failure == 'install' and args[-1].endswith('.test'):
                return subprocess.CompletedProcess(argv, 0,
                    b'firstInstallTime=changed\nlastUpdateTime=changed\n', b'')
            output = (b'unsupported diagnostic' if self.managed_failure == 'diagnostic' else
                      b'  firstInstallTime=2026-12-01 01:00:00\n  lastUpdateTime=2026-12-01 01:00:00\n')
        elif args[:3] == ['shell', 'ps', '-A']:
            self.ps_reads += 1
            if self.managed_failure == 'active' and self.ps_reads == 2:
                output = b'NAME\ncom.negi.survey\n'
        elif 'sha256sum' in args:
            output = (self.m['artifacts']['model']['sha256'] + '  model\n').encode()
        if output is not None:
            return subprocess.CompletedProcess(argv, 0, output, b'')
        return self.fake_runtime_adb(argv, **kwargs)

    def managed_registration(self):
        root = self.root / 'state'
        root.mkdir(mode=0o700)
        registration = {
            'host': c.socket.gethostname(), 'uid': c.os.getuid(), 'state_root': str(root.resolve()),
            'operator': 'test administrator', 'serial': self.m['serial'], 'device_id': 'known-test-device',
            'boot_id': '11111111-1111-1111-1111-111111111111', 'assumptions': c.LOCAL_ASSUMPTIONS,
            'initial_confirmation': {'respondent_data_protected': True, 'pending_uploads_protected': True,
                                     'safe_initial_Survey_state': True},
            'install_identity': {p: {'firstInstallTime': '2026-12-01 01:00:00',
                                     'lastUpdateTime': '2026-12-01 01:00:00'}
                                 for p in (self.m['package'], self.m['package'] + '.test')},
            'build_records': {'A0': str(self.root / 'local-build/record.json')},
        }
        c.save(root / (c.digest(self.m['serial'].encode()) + '.registration.json'), c.encode(registration))

    def test_actual_local_provider_bootstrap_reentry_and_lock_release(self):
        self.managed_setup()
        # No provider/admission/build validator is mocked: only OS command responses and file fixtures.
        with patch.object(c, 'REPO_ROOT', self.managed_repo), \
                patch.object(c.subprocess, 'run', side_effect=self.managed_subprocess):
            c.record_build(self.m, self.m['arms'][0], self.root / 'local-build', self.model_input)
            self.managed_registration()
            result = self.operate()
            self.assertEqual(result['execution'], 'SAFE_COMPLETION')
            self.assertEqual(result['reservation_status'], 'VERIFIED_COMPLETE')
            self.assertEqual(result['gpu_isolation'], 'UNVERIFIED')
            proofs = [c.load(p) for p in (self.root / 'evidence').glob('*.admission.json')]
            self.assertEqual({p['mode'] for p in proofs}, {'bootstrap', 'reentry'})
            self.assertTrue(all(p['observed_facts']['host_lock_held'] for p in proofs))
            self.assertTrue(all('pending_uploads_protected' not in p['observed_facts'] for p in proofs))
            self.assertTrue(all(p['operating_assumptions'] == c.LOCAL_ASSUMPTIONS for p in proofs))
            self.assertTrue(all(p['local_build_record']['record_sha256'] for p in proofs))
            self.assertEqual(self.instrumented, 2)
        self.assertFalse(c._HELD_LOCKS)
        self.assertFalse(list((self.root / 'state').glob('*.unsafe.json')))

    def test_actual_local_provider_rejections_and_durable_uncertainty(self):
        original = self.root
        for failure in ('active', 'device', 'boot', 'diagnostic', 'unknown', 'provenance', 'timeout', 'registration',
                        'install', 'protection', 'trust-boundary', 'artifact'):
            with self.subTest(failure=failure):
                self.root = original / failure
                self.root.mkdir()
                self.managed_setup(failure)
                with patch.object(c, 'REPO_ROOT', self.managed_repo), \
                        patch.object(c.subprocess, 'run', side_effect=self.managed_subprocess):
                    c.record_build(self.m, self.m['arms'][0], self.root / 'local-build', self.model_input)
                    self.managed_registration()
                    if failure == 'unknown': self.runtime = 'unattributed old runtime\n'
                    if failure == 'provenance':
                        (self.managed_repo / c.HARNESS_FILES[0]).write_text('changed after build')
                    if failure in ('protection', 'trust-boundary'):
                        path = next((self.root / 'state').glob('*.registration.json'))
                        registration = c.load(path)
                        if failure == 'protection': registration['initial_confirmation']['pending_uploads_protected'] = False
                        else: registration['assumptions'] = []
                        path.write_bytes(c.encode(registration))
                    if failure == 'artifact':
                        (self.root / 'local-build/test_apk.apk').write_bytes(b'unverified APK')
                    if failure == 'registration':
                        next((self.root / 'state').glob('*.registration.json')).unlink()
                    with self.assertRaises(c.Rejected): self.operate()
                    self.assertFalse(c._HELD_LOCKS)
                    if failure == 'timeout':
                        self.assertEqual(self.instrumented, 1)
                        self.assertTrue(list((self.root / 'state').glob('*.unsafe.json')))
                        self.assertEqual(c.load(self.root / 'evidence/verdict.json')['reservation_status'], 'DURABLY_BLOCKED')
                        for state in (self.root / 'state').glob('*.unsafe.json'): state.unlink()
                        self.runtime = None
                        with self.assertRaisesRegex(c.Rejected, 'Interrupted execution history'):
                            c.operate(self.m, self.root / 'retry', True, self.root / 'state')
                        self.assertEqual(self.instrumented, 1)
                    else:
                        self.assertEqual(self.instrumented, 0)
                        self.assertFalse(list((self.root / 'state').glob('*.unsafe.json')))
        self.root = original

    def test_actual_provider_requires_live_lock_not_registration_flags(self):
        self.managed_setup()
        with patch.object(c, 'REPO_ROOT', self.managed_repo), \
                patch.object(c.subprocess, 'run', side_effect=self.managed_subprocess):
            c.record_build(self.m, self.m['arms'][0], self.root / 'local-build', self.model_input)
            self.managed_registration()
            evidence = c.Evidence(self.root / 'outside-lock', self.m)
            evidence.state = self.root / 'state' / (c.digest(self.m['serial'].encode()) + '.unsafe.json')
            with self.assertRaisesRegex(c.Rejected, 'lock to remain held'):
                c.device_admission_evidence(self.m, self.m['arms'][0], evidence)
        self.assertEqual(self.instrumented, 0)

    def test_build_workflow_failure_cannot_create_trusted_record(self):
        self.managed_setup()
        def failed_build(argv, **kwargs):
            if argv == c.BUILD_COMMAND:
                return subprocess.CompletedProcess(argv, 1, b'partial build', b'failed')
            return self.managed_subprocess(argv, **kwargs)
        with patch.object(c, 'REPO_ROOT', self.managed_repo), \
                patch.object(c.subprocess, 'run', side_effect=failed_build):
            with self.assertRaisesRegex(c.Rejected, 'Build failed'):
                c.record_build(self.m, self.m['arms'][0], self.root / 'failed-build', self.model_input)
        self.assertFalse((self.root / 'failed-build/record.json').exists())
        self.assertEqual((self.root / 'failed-build/stdout').read_bytes(), b'partial build')

    def bundle(self):
        evidence = c.Evidence(self.root / 'evidence', self.m)
        evidence.finish('unsupported execution', c.validate(self.m))
        return evidence.path

    def test_no_overwrite(self):
        path = self.bundle()
        with self.assertRaises(FileExistsError):
            c.Evidence(path, self.m)

    def test_evidence_tampering(self):
        path = self.bundle()
        (path / 'manifest.json').write_text('{}')
        with self.assertRaisesRegex(c.Rejected, 'checksum'):
            c.verify(path)

    def test_evidence_extra_missing_and_symlink(self):
        path = self.bundle()
        extra = path / 'extra'
        extra.write_text('unexpected')
        with self.assertRaisesRegex(c.Rejected, 'inventory'):
            c.verify(path)
        extra.unlink()
        (path / 'manifest.json').unlink()
        with self.assertRaises(c.Rejected):
            c.verify(path)
        (path / 'manifest.json').symlink_to(Path(__file__).with_name('example.json'))
        with self.assertRaisesRegex(c.Rejected, 'Nonregular'):
            c.verify(path)

    def test_missing_or_stale_terminal_never_accepted(self):
        path = self.bundle()
        for runtime in ('', 'CONFIRMED native-terminal\nCONFIRMED terminal-cleanup\n'):
            with self.subTest(runtime=runtime):
                (path / 'runtime.txt').write_text(runtime)
                verdict = c.load(path / 'verdict.json')
                verdict['verdict'] = 'SAFE_COMPLETION'
                (path / 'verdict.json').write_bytes(c.encode(verdict))
                (path / 'checksums.json').write_bytes(c.encode({
                    p.name: c.digest(p.read_bytes()) for p in path.iterdir() if p.name != 'checksums.json'
                }))
                with self.assertRaisesRegex(c.Rejected, 'fresh native terminal/safepoint/cleanup'):
                    c.verify(path)

    def test_result_schema_and_phase_consistency(self):
        row = self.result_row()
        unit = {'fixture': 'Q13_PARTIAL'}
        c.verify_result(row, unit, {'eval': 1, 'followup': 1})
        cases = [({'schemaVersion': 3}, None), ({'schemaVersion': True}, None),
                 ({'rawFollowup': None}, None), ({'acceptedFollowup': None}, None),
                 ({'followupAccepted': False}, None), ({'productionFollowupPolicyAccepted': False}, None),
                 ({'productionPolicyDecision': 'ACHIEVED'}, None), ({'productionPolicyDecision': 'UNKNOWN'}, None),
                 ({'score': 93}, None), ({'score': True}, None), ({'rawMissingIds': []}, None),
                 ({'canonicalMissingPoints': []}, None),
                 ({'expectedDecisionMatch': False}, None), ({'followupNeeded': False}, None),
                 ({'followupBehaviorMatch': False}, None), ({'rawEval': '{} trailing'}, None),
                 ({'rawEval': '{"score":45,"score":46}'}, None), ({'unexpected': True}, None),
                 ({'evalTimedOut': True}, None), ({'productionParseSuccess': False}, None),
                 ({'followupObservedElapsedMs': True}, None), ({'rawFollowup': 42}, None),
                 ({}, {'eval': 1, 'followup': 0})]
        for changes, counts in cases:
            with self.subTest(changes=changes, counts=counts):
                changed = copy.deepcopy(row)
                changed.update(changes)
                with self.assertRaises((c.Rejected, ValueError)):
                    c.verify_result(changed, unit, counts or {'eval': 1, 'followup': 1})
        for name in row:
            with self.subTest(missing=name):
                changed = copy.deepcopy(row)
                del changed[name]
                with self.assertRaises(c.Rejected): c.verify_result(changed, unit, {'eval': 1, 'followup': 1})
        for key, value in [('top_p', float('nan')), ('top_k', True), ('max_tokens', 0)]:
            changed = copy.deepcopy(row)
            changed['runtime'][key] = value
            with self.assertRaises(c.Rejected): c.verify_result(changed, unit, {'eval': 1, 'followup': 1})

    def test_legitimate_zero_followup_and_legacy_eval_json(self):
        for category in ('COMPLETE', 'PARTIAL'):
            row = self.result_row(category, False)
            c.verify_result(row, {'fixture': 'Q13_' + category}, {'eval': 1, 'followup': 0})
            row['rawFollowup'] = 'unaccounted generated question'
            with self.assertRaises(c.Rejected):
                c.verify_result(row, {'fixture': 'Q13_' + category}, {'eval': 1, 'followup': 0})
        row = self.result_row()
        evaluation = c.json.loads(row['rawEval'])
        del evaluation['followup_needed']
        row.update(rawEval='```JSON\n' + c.json.dumps(evaluation) + '\n```', followupNeeded=None)
        c.verify_result(row, {'fixture': 'Q13_PARTIAL'}, {'eval': 1, 'followup': 1})
        row.update(productionPolicyDecision='LIMIT_REACHED', expectedDecisionMatch=False,
                   rawFollowup=None, acceptedFollowup=None, followupAccepted=False,
                   productionFollowupPolicyAccepted=False, followupObservedElapsedMs=None,
                   followupBehaviorMatch=False, unexpectedNoFollowup=True, classification='EXPECTATION_MISMATCH')
        c.verify_result(row, {'fixture': 'Q13_PARTIAL'}, {'eval': 1, 'followup': 0})

    def test_result_contradiction_and_failure_preserve_nonrefundable_execution(self):
        for mode in ('contradictory', 'result-failure'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as directory:
                self.root = Path(directory)
                self.integration_manifest()
                with patch.object(c, 'device_admission_evidence', side_effect=lambda *args: self.technical_evidence()), \
                        patch.object(c.subprocess, 'run', side_effect=self.fake_integration_adb(mode)) as run:
                    with self.assertRaises(c.Rejected): self.operate()
                    self.assertEqual(self.instrumented, 1)
                    self.assertTrue(list((self.root / 'evidence').glob('*.results.ndjson')))
                    self.assertTrue(list((self.root / 'state').glob('*.started.json')))
                    self.assertTrue(list((self.root / 'state').glob('*.unsafe.json')))
                    self.assertEqual(c.verify(self.root / 'evidence')['execution'], 'BLOCKED')
                    calls = run.call_count
                    with self.assertRaisesRegex(c.Rejected, 'Persistent unsafe'):
                        c.operate(self.m, self.root / 'retry', True, self.root / 'state')
                    self.assertEqual(run.call_count, calls)

    def test_order_identity_repetitions_and_equivalent_serialization(self):
        self.integration_manifest()
        arm = self.m['arms'][0]
        arm['fixtures'] = {'PARTIAL': 2, 'UNHELPFUL': 1, 'COMPLETE': 1}
        arm['fixture_order'] = ['PARTIAL', 'COMPLETE', 'PARTIAL', 'UNHELPFUL']
        c.validate(self.m)
        expected = ['Q13_' + category for category in arm['fixture_order']]
        self.assertEqual([u['fixture'] for u in c.units(self.m, arm)], expected)
        equivalent = c.decode(c.encode(self.m))
        equivalent['arms'][0]['fixtures'] = dict(reversed(list(arm['fixtures'].items())))
        self.assertEqual(c.encode(self.m), c.encode(equivalent))
        self.assertEqual([u['fixture'] for u in c.units(equivalent, equivalent['arms'][0])], expected)
        reordered = copy.deepcopy(self.m)
        reordered['arms'][0]['fixture_order'].reverse()
        self.assertNotEqual(c.digest(c.encode(reordered)), c.digest(c.encode(self.m)))
        for value in ([], ['PARTIAL'] * 4, ['UNKNOWN'] * 4, 'PARTIAL', [True] * 4):
            changed = copy.deepcopy(self.m)
            changed['arms'][0]['fixture_order'] = value
            with self.assertRaises(c.Rejected): c.validate(changed)

    def reseal(self, path):
        (path / 'checksums.json').write_bytes(c.encode({
            p.name: c.file_hash(p) for p in path.iterdir() if p.name != 'checksums.json'}))

    def test_verification_enforces_v2_order_and_reads_legacy_plan_without_rewriting(self):
        self.integration_manifest()
        for arm in self.m['arms']:
            arm['fixtures'] = {'PARTIAL': 1, 'UNHELPFUL': 1, 'COMPLETE': 0}
            arm['fixture_order'] = ['PARTIAL', 'UNHELPFUL']
        with patch.object(c, 'device_admission_evidence', side_effect=lambda *args: self.technical_evidence()), \
                patch.object(c.subprocess, 'run', side_effect=self.fake_integration_adb()): self.operate()
        path = self.root / 'evidence'
        plan = c.load(path / 'execution-plan.json')
        (path / 'execution-plan.json').write_bytes(c.encode(list(reversed(plan))))
        self.reseal(path)
        with self.assertRaisesRegex(c.Rejected, 'Execution order'): c.verify(path)
        (path / 'execution-plan.json').write_bytes(c.encode(plan))
        self.reseal(path)
        self.assertEqual(c.verify(path)['execution'], 'SAFE_COMPLETION')
        manifest = c.load(path / 'manifest.json')
        manifest['arms'][0]['fixture_order'] = ['UNHELPFUL', 'PARTIAL']
        manifest['arms'][0]['fixtures'] = {'PARTIAL': 1, 'UNHELPFUL': 1, 'COMPLETE': 0}
        (path / 'manifest.json').write_bytes(c.encode(manifest))
        self.reseal(path)
        with self.assertRaisesRegex(c.Rejected, 'Fixture count|Execution order'): c.verify(path)
        legacy = copy.deepcopy(self.m)
        legacy['version'] = 1
        for arm in legacy['arms']: del arm['fixture_order']
        (path / 'manifest.json').write_bytes(c.encode(legacy))
        for admission_path in path.glob('*.admission.json'):
            admission = c.load(admission_path)
            admission['manifest_sha256'] = c.digest(c.encode(legacy))
            admission_path.write_bytes(c.encode(admission))
        self.reseal(path)
        path.chmod(0o755)  # Offline legacy reading never silently repairs historical permissions.
        for entry in path.iterdir(): entry.chmod(0o644)
        hashes = {p.name: c.file_hash(p) for p in path.iterdir()}
        modes = {p.name: p.stat().st_mode for p in path.iterdir()}
        self.assertEqual(c.verify(path)['execution'], 'SAFE_COMPLETION')
        self.assertEqual(hashes, {p.name: c.file_hash(p) for p in path.iterdir()})
        self.assertEqual(modes, {p.name: p.stat().st_mode for p in path.iterdir()})
        (path / 'execution-plan.json').write_bytes(c.encode(list(reversed(plan))))
        self.reseal(path)
        with self.assertRaisesRegex(c.Rejected, 'command order'): c.verify(path)
        with patch.object(c.subprocess, 'run') as run:
            for execute in (False, True):
                with self.assertRaisesRegex(c.Rejected, 'Legacy manifests are read-only'):
                    c.operate(legacy, self.root / 'legacy-run', execute, self.root / 'state')
            run.assert_not_called()

    def test_zero_followup_execution_remains_valid(self):
        for mode in ('zero-followup', 'complete'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as directory:
                self.root = Path(directory)
                self.integration_manifest()
                if mode == 'complete':
                    for arm in self.m['arms']:
                        arm['fixtures'] = {'COMPLETE': 1, 'PARTIAL': 0, 'UNHELPFUL': 0}
                        arm['fixture_order'] = ['COMPLETE']
                with patch.object(c, 'device_admission_evidence', side_effect=lambda *args: self.technical_evidence()), \
                        patch.object(c.subprocess, 'run', side_effect=self.fake_integration_adb(mode)):
                    self.assertEqual(self.operate()['execution'], 'SAFE_COMPLETION')
                verdict = c.load(self.root / 'evidence/verdict.json')
                self.assertEqual(verdict['observed_requests']['followup'], 0)

    def test_actual_provider_generated_records_and_receipts_are_private_under_umask_zero(self):
        mask = os.umask(0)
        try:
            self.managed_setup()
            seen = []
            def private_dispatch(argv, **kwargs):
                if argv[3:6] == ['shell', 'am', 'instrument']:
                    unsafe = next((self.root / 'state').glob('*.unsafe.json'))
                    self.assertEqual(unsafe.stat().st_mode & 0o777, 0o600)
                    seen.append(unsafe.name)
                return self.managed_subprocess(argv, **kwargs)
            with patch.object(c, 'REPO_ROOT', self.managed_repo), \
                    patch.object(c.subprocess, 'run', side_effect=private_dispatch):
                c.record_build(self.m, self.m['arms'][0], self.root / 'local-build', self.model_input)
                self.managed_registration()
                self.assertEqual(self.operate()['execution'], 'SAFE_COMPLETION')
            self.assertEqual(len(seen), 2)
            for folder in ('local-build', 'evidence', 'state'):
                path = self.root / folder
                self.assertEqual(path.stat().st_mode & 0o777, 0o700)
                self.assertTrue(all(p.stat().st_mode & 0o777 == 0o600 for p in path.iterdir()))
            registration = next((self.root / 'state').glob('*.registration.json'))
            registration.chmod(0o644)
            with patch.object(c.subprocess, 'run', side_effect=self.managed_subprocess):
                with self.assertRaisesRegex(c.Rejected, 'private'):
                    c.operate(self.m, self.root / 'public-registration', True, self.root / 'state')
            self.assertEqual(registration.stat().st_mode & 0o777, 0o644)
        finally: os.umask(mask)

    def test_legacy_manifest_binding_and_claim_cannot_be_replayed_as_v2(self):
        self.integration_manifest()
        legacy = copy.deepcopy(self.m)
        legacy['version'] = 1
        for arm in legacy['arms']: del arm['fixture_order']
        root = self.root / 'state'
        c.private_directory(root)
        key = c.digest(c.encode([self.m['serial'], self.m['run_id']]))
        binding = root / (key + '.manifest.json')
        c.save(binding, c.encode({'manifest_sha256': c.digest(c.encode(legacy))}))
        claim = root / (c.digest(c.encode([self.m['serial'], self.m['run_id'], 'A0'])) + '.claim.json')
        c.save(claim, c.encode({'evidence': 'historical-evidence-must-remain'}))
        original = {p.name: p.read_bytes() for p in (binding, claim)}
        def proof(*args): return {**self.technical_evidence(), 'qualified_prior_claims': [claim.name]}
        with patch.object(c, 'device_admission_evidence', side_effect=proof), \
                patch.object(c.subprocess, 'run', side_effect=self.fake_integration_adb()):
            with self.assertRaisesRegex(c.Rejected, 'Experiment manifest identity changed'): self.operate()
            self.assertEqual(self.instrumented, 0)
            binding.unlink()  # Simulate retained claim even if its companion binding is missing.
            with self.assertRaises(FileExistsError):
                c.operate(self.m, self.root / 'claim-replay', True, root)
            self.assertEqual(claim.read_bytes(), original[claim.name])
        self.assertFalse(list(root.glob('*.unsafe.json')))

    def test_private_creation_with_permissive_umask_and_missing_parents(self):
        mask = os.umask(0)
        try:
            evidence = c.Evidence(self.root / 'new-parent' / 'evidence', self.m)
            evidence.finish('private', c.validate(self.m))
            self.assertEqual((evidence.path.parent.stat().st_mode & 0o777), 0o700)
            self.assertEqual((evidence.path.stat().st_mode & 0o777), 0o700)
            self.assertTrue(all(p.stat().st_mode & 0o777 == 0o600 for p in evidence.path.iterdir()))
            root = self.root / 'state'
            with c.device_lock('serial', root):
                for name in ('registration.json', 'started.json', 'unsafe.json', 'pending-atomic-write.json'):
                    c.save(root / name, b'private')
                self.assertEqual(root.stat().st_mode & 0o777, 0o700)
                self.assertTrue(all(p.stat().st_mode & 0o777 == 0o600 for p in root.iterdir()))
        finally: os.umask(mask)

    def test_existing_unsafe_destinations_reject_without_chmod_or_device_commands(self):
        self.approved()
        root = self.root / 'state'
        root.mkdir(mode=0o700)
        root.chmod(0o755)
        with patch.object(c.subprocess, 'run') as run:
            with self.assertRaisesRegex(c.Rejected, 'private'):
                c.operate(self.m, self.root / 'evidence', True, root)
            run.assert_not_called()
        self.assertEqual(root.stat().st_mode & 0o777, 0o755)
        root.chmod(0o700)
        lock = root / (c.digest(b'serial') + '.lock')
        lock.write_bytes(b'unchanged')
        lock.chmod(0o644)
        with self.assertRaisesRegex(c.Rejected, 'lock is not private'):
            with c.device_lock('serial', root): self.fail('Unsafe lock admitted')
        self.assertEqual(lock.stat().st_mode & 0o777, 0o644)
        self.assertEqual(lock.read_bytes(), b'unchanged')
        link = self.root / 'link'
        link.symlink_to(root, target_is_directory=True)
        with self.assertRaises(c.Rejected):
            with c.device_lock('serial', link): self.fail('Symlink state root admitted')
        destination = root / 'registration.json'
        destination.symlink_to(lock)
        with self.assertRaises(FileExistsError): c.save(destination, b'overwrite')
        self.assertEqual(lock.read_bytes(), b'unchanged')


if __name__ == '__main__':
    unittest.main()
