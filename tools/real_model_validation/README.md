# Local managed Survey runtime controller

Standard-library Python, macOS/Linux. Operational only within an explicitly accepted
**single-administrator, single-host, dedicated-device** boundary. The real provider
performs local filesystem and read-only ADB checks; it is no longer a placeholder.
It does not establish hardware-wide GPU exclusivity, SDK-internal quiescence,
cryptographic attestation, or protection against a malicious administrator.

The supported adapter is deliberately Q13-specific: A0/A2 arms, the existing
PARTIAL/UNHELPFUL/COMPLETE fixtures, `com.negi.survey.local.issue98` and its `.test`
instrumentation package, the existing English/Swahili config assets, and the
Gemma model path checked by `command()`. It is not a general Android test runner.

## Manifest ordering and compatibility

New operations require manifest **version 2**. Each arm retains bounded `fixtures`
counts and supplies an explicit `fixture_order` array, for example
`["PARTIAL", "PARTIAL", "UNHELPFUL", "UNHELPFUL", "COMPLETE"]`. Counts must match
the array exactly. Array order, including repetitions, is bound by the canonical
manifest digest and used by planning, execution and verification. JSON object-key
order and whitespace do not change the execution sequence or identity.

Version 1 is read-only: `plan` reports counts without inventing an intended order;
`verify` checks the preserved execution plan, command order and runtime chain.
`preflight`, `run` and `record-build` reject v1 before device/build operations.
Complete historical report-schema-2 evidence and historical receipts remain
readable; incomplete or failed evidence is never upgraded to a successful result.
Do not rewrite old manifests, receipts, evidence or build records. Existing claim
and manifest-binding keys are unchanged across versions: a consumed run/arm cannot
be replayed by upgrading its manifest or changing its sequence. A new experiment
identity requires separate authorization and cannot reset consumed budgets.

## Evidence privacy

Controller-created sensitive directories use 0700 and files use 0600 at creation,
independent of a permissive caller umask. This covers missing output parents,
evidence, build records/APKs, device locks, execution receipts and records written
with `save()` (including registration or pending atomic-write files). Files are
created exclusively, fsynced, and never overwritten by that helper.

Existing active state roots, locks, registrations and build records must be
owner-private regular files/directories; symlink or permissive destinations fail
closed. There is no automatic chmod or recursive permission repair. Historical
offline evidence is read without changing its permissions or bytes. If old active
records need privacy migration, use a separately audited, byte-identical private
copy while preserving the original and replay history. Use `umask 077` when
manually preparing operator registration files or external maintenance evidence.

## Operating boundary and reservation

The administrator controls the device, trusted host/toolchain/build records and all
Survey starts, including background automation. Only this controller may initiate
Survey/runtime work during a reservation. Use one canonical state root/account for
the device; no alternate controllers/hosts, out-of-band app launches, state deletion
or unreviewed installation/data changes. Other applications' GPU usage is outside
this **managed Survey runtime isolation** contract.

The per-device flock is acquired before admission and held through execution,
evidence verification and verdict creation. Admission checks that the original lock
inode/handle is still held. It rereads serial, hardware serial, boot UUID, both
packages' install timestamps and Survey process names. Missing, ambiguous or
inaccessible diagnostics fail with the command/diagnostic named. A process snapshot
or registration flag alone never grants admission.

Normal release follows verified run-scoped terminal, safepoint and cleanup evidence.
On timeout, crash or uncertain cleanup, the OS lock can release, but UNRESOLVED state
and unmatched started receipts retain a durable admission block for cooperating
controllers. There is no automatic cleanup, retry, state reset or recovery. This is
exclusion within the operating boundary, not a device-wide hardware fence.

## Initial registration (explicit operator action)

Under `~/.local/state/survey2026-real-model/` (owner-only directory, mode 0700), create
`SHA256(adb_serial).registration.json`. Registration and build records must be regular,
non-symlink files owned by the current UID, mode 0600.
Use the actual hostname, UID and absolute canonical state root. Minimal schema:

```json
{
  "host": "HOSTNAME", "uid": 501,
  "state_root": "/Users/ADMIN/.local/state/survey2026-real-model",
  "operator": "ADMIN", "serial": "ADB_SERIAL", "device_id": "HARDWARE_SERIAL",
  "boot_id": "CURRENT_BOOT_UUID",
  "assumptions": ["single-administrator", "single-host", "dedicated-test-device",
                  "no-out-of-band-Survey-or-runtime-starts", "preserve-host-history"],
  "initial_confirmation": {
    "respondent_data_protected": true,
    "pending_uploads_protected": true,
    "safe_initial_Survey_state": true
  },
  "install_identity": {
    "com.negi.survey.local.issue98": {
      "firstInstallTime": "EXACT_DIAGNOSTIC_VALUE", "lastUpdateTime": "EXACT_DIAGNOSTIC_VALUE"
    },
    "com.negi.survey.local.issue98.test": {
      "firstInstallTime": "EXACT_DIAGNOSTIC_VALUE", "lastUpdateTime": "EXACT_DIAGNOSTIC_VALUE"
    }
  },
  "build_records": {"A0": "/PRIVATE/A0-build/record.json", "A2": "/PRIVATE/A2-build/record.json"}
}
```

Obtain identity from read-only `adb -s SERIAL get-serialno`, `shell getprop ro.serialno`,
`exec-out cat /proc/sys/kernel/random/boot_id` and `shell dumpsys package PACKAGE`
for both packages. The provider independently rechecks these values. The administrator
must establish a safe initial Survey state and protect respondent data/uploads;
these confirmations remain **operator statements**, not synthesized observations.
If protection or ownership is unknown, do not register/run. Inspect and prevent
competing Survey/background runtime starts under the stated operating boundary.

The experiment manifest also requires `approved: true` and `device_authorization`
with matching serial/device_id, `dedicated_device: true`, and initial `mode` of
`bootstrap` or `reentry`. This separate authorization cannot replace technical checks.
The example remains unapproved, illustrative and non-executable.

## Trusted local build records

No existing APK/hash list or declared commit is sufficient. The explicit future
`record-build` workflow runs a fixed offline Gradle build, captures actual source
inputs before/after, logs the exact invocation and exit status, requires fresh APK
outputs, retains their bytes, checks the packaged config against the captured main
asset and hashes the actual supplied model. It records source baseline, modified
and untracked files, ignored source assets, submodule inputs/HEADs, local tool
configuration, host/account and relevant environment paths. Inputs must remain
unchanged throughout the build. Failed builds retain partial evidence but no final
trusted record.

Keep the experiment manifest/model/record directory **outside the checkout**, so
filling output hashes does not alter captured source inputs:

```sh
python3 tools/real_model_validation/controller.py record-build /PRIVATE/experiment.json \
  --arm A0 --model /PRIVATE/gemma-3n-E4B-it-int4.litertlm --output /PRIVATE/new-A0-build
```

This command explicitly performs a host APK build when an operator later invokes
it; plan/preflight/run never invoke it. It uses `BUILD_COMMAND` in controller.py,
forces task execution, skips model downloads and unrelated asset/submodule checks,
and disables embedded secrets. Source dependencies/submodule/model assets must
already be provisioned. It does not install APKs. Packaging/signing/device behavior
are separate acceptance activities.

Copy the computed identities into the external experiment manifest and register the
resulting `record.json`. Do not hand-author or repair build records. The provider
checks protected records/logs, captured before/after/current source snapshots,
actual retained APK bytes/config and model input against the selected arm and current
harness files. A changed checkout/model or mismatched APK fails admission. Each arm
needs its own matching source snapshot/build record and separately verified installed
artifacts; no source restoration or APK switching is performed automatically.

Records are trusted because the single administrator controls the local recording
workflow, tools and storage. They are not signed attestations or hermetic-build
proofs; dependencies/caches and the administrator remain trusted.

## Bootstrap, re-entry and operator-assisted requalification

Bootstrap permits absent/empty runtime logs and a missing result directory only
after registration, independent identity/install checks, build verification, no
competing Survey processes and explicit initial safe-state confirmation. The harness
creates its own result directory. Unattributed old logs reject bootstrap.

A clean/uninstalled device is not inference-ready. Through a separately authorized
deployment workflow, install a matching trusted app/instrumentation pair, provision
the verified model/runtime assets, and establish the safe dedicated-device boundary
before registering current boot/install identities. Retired registration, old
receipts and spent claims must remain preserved. A fresh installation does not
erase history: apply the audited requalification procedure below before a new
authorized bootstrap. `plan` does not authorize deployment or inference.

Re-entry requires matching boot/install identity, paired durable receipts, a fresh
scoped prior cleanup journal/hash and re-verification of that prior unit. Missing
logs, changed boot/install stamps, unknown ownership, unmatched/orphaned receipts
or unresolved state reject admission. Missing files are never inferred to mean
pristine state. Claims and manifest bindings prevent replay across output directories.

For reboot, reinstall, interruption or lost evidence, stop using the device for
Survey work. There is no automatic requalification. The administrator must:

1. Preserve all host/device evidence and respondent artifacts/pending uploads;
   investigate the cause and independently establish runtime termination and a safe
   new initial state. Host process exit or removing a state file is insufficient.
   If that cannot be established, keep the device blocked.
2. Hold the existing device lock during maintenance. Create an owner-only audit
   directory outside the checkout; preserve the old registration, unsafe state,
   started/completed receipts, referenced evidence and relevant test-only runtime logs.
   Verify copies before any active-state migration. Never clear application data.
3. Preserve active `.claim.json` and `.manifest.json` files unchanged for replay
   protection. Copy claims into the audit directory too. Move only reviewed old
   lifecycle receipts/unsafe state into the audit after genuine recovery; retain
   every original byte. No controller command performs this migration.
4. Write a nonempty `checksums.json` mapping flat archived filenames to their actual
   SHA256. Retain referenced evidence directories at their original locations.
   If a test-only runtime journal must be retired for a new qualification, first
   preserve it and establish genuine termination; do not remove respondent artifacts.
5. Explicitly create a new registration for the observed boot/install identities and
   safe initial state, with `qualification_archive` pointing to the audit checksum
   index. Use a new experiment run ID and bootstrap authorization. The provider
   verifies archived files; only unchanged, archived replay claims are exempted from
   the *pristine-history* test. Those active claims still prohibit replay.

This manual, audited operation is a new operator qualification, not evidence that
an interrupted execution cleaned itself up. No recovery is authorized merely by
rebooting, reinstalling, missing logs or updating registration fields.

## Execution, evidence and validation

```sh
python3 tools/real_model_validation/controller.py plan tools/real_model_validation/example.json
python3 tools/real_model_validation/controller.py preflight /PRIVATE/experiment.json --arm A0 --output /PRIVATE/new-preflight
python3 tools/real_model_validation/controller.py run /PRIVATE/experiment.json --arm A0 --output /PRIVATE/new-run
python3 tools/real_model_validation/controller.py verify /PRIVATE/new-run
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tools/real_model_validation -p 'test_*.py'
git diff --check
```

Controller V4/Harness V5 execution safeguards remain: explicit serial; verified APK,
test APK, config and model; bounded Q13 fixtures; one outstanding request; non-refundable
EVAL/FOLLOWUP limits; expected sampling checked before repository dispatch; strict
GPU/no fallback; fresh run-scoped terminal/safepoint/cleanup verification before the
next unit; durable state immediately before mutation; no inference retries. Limits
are repository admissions, not SDK-internal calls. Existing legacy harness behavior
and production sampling are unchanged.

Evidence retains authorization/registration identity, operator confirmations,
operating assumptions, separately observed facts, local build-record references,
exact commands/results, raw runtime/results, counts, verdict and checksums. Verdicts
state reservation completion or durable blocking and continue to mark hardware GPU
isolation UNVERIFIED. Offline checksums detect changes, not malicious rewriting by
the trusted administrator. Diagnostic preflight success alone does not grant admission.

Successful execution evidence requires the complete supported result schema 2,
valid production parsing, a non-failure production decision, and result/output
fields consistent with the admitted phases and runtime blocks. GENERATE requires
one confirmed FOLLOWUP and accepted generated text; ACHIEVED/LIMIT_REACHED require
zero FOLLOWUP and no generated output. An unexpected but internally consistent
decision is retained as an expectation mismatch, not semantic acceptance. Malformed,
rejected or interrupted observations retain raw/partial evidence and durable
execution exclusion; they do not become successful observations or refundable calls.

Acceptance tests exercise the **actual provider, admission validator and build-record
workflow**, mocking only subprocess/ADB responses and using real temporary files.
They cover bootstrap/re-entry, lock lifecycle, active Survey work, wrong device/boot,
changed installation, unsupported diagnostics, unknown ownership, missing protection,
provenance mismatch and durable timeout blocking, plus result/phase consistency,
ordered-manifest identity and replay compatibility, and private creation under a
permissive umask. Host tests do not establish model quality or device admission;
each future deployment still needs current operator qualification and artifact checks.
