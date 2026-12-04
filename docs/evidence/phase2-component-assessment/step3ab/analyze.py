"""Recompute Step 3 metrics from preserved raw output and the pre-inference protocol."""
from pathlib import Path
from decimal import Decimal
import ast, json, statistics, hashlib
out = Path(__file__).resolve().parent
previous = out.parents[1] / 'phase2-schema' / 'step2e' / 'analyze.py'
# Reuse only the corrected pure metric function; never execute historical file writes.
module = ast.parse(previous.read_text())
function = next(x for x in module.body if isinstance(x, ast.FunctionDef) and x.name == 'raw_measure')
namespace = {'json': json, 'Decimal': Decimal}
exec(compile(ast.Module(body=[function], type_ignores=[]), str(previous), 'exec'), namespace)
raw_measure = namespace['raw_measure']

def unique_object(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError('Duplicate object key: ' + key)
        obj[key] = value
    return obj

def candidate(raw, ids):
    try:
        obj = json.loads(raw, object_pairs_hook=unique_object)
        assert type(obj) is dict and set(obj) == {'components'}
        values = obj['components']
        assert type(values) is dict and set(values) == set(ids)
        assert all(type(v) is str and v in {'supplied', 'missing', 'ambiguous'} for v in values.values())
        return values, 'ACHIEVED' if all(v == 'supplied' for v in values.values()) else 'GENERATE'
    except (ValueError, AssertionError, TypeError):
        return {}, 'FAILURE'

assert candidate('{"components":{"a":"missing","a":"supplied"}}', ['a'])[1] == 'FAILURE'
assert candidate('{"components":{"a":true}}', ['a'])[1] == 'FAILURE'
protocol = json.loads((out / 'frozen-protocol.json').read_text())
expected = {(x['language'], x['fixtureId']): x for x in protocol}
rows = [json.loads(line) for p in sorted(out.glob('*-results.ndjson')) for line in p.read_text().splitlines()]
assert len(rows) in (8, 24)
index = {(x['arm'], x['language'], x['fixtureId']): x for x in rows}
assert len(index) == len(rows)
sessions = []
for p in sorted(out.glob('*-results.ndjson')):
    stem = p.name.removesuffix('-results.ndjson')
    count = len(p.read_text().splitlines())
    runtime = (out / (stem + '-runtime.txt')).read_text()
    timeline = (out / (stem + '-timeline.txt')).read_text()
    assert runtime.count('BEGIN component-request') == count
    assert runtime.count('CONFIRMED native-terminal') == count
    assert 'CONFIRMED terminal-cleanup' in runtime and runtime.rstrip().endswith('REUSED terminal-cleanup CONFIRMED')
    assert not any(s in runtime for s in ['STOP ', 'UNCONFIRMED', 'FAILED terminal-cleanup', 'phase=FOLLOWUP'])
    assert timeline.count('sendMessageAsync(text):') == count
    assert timeline.count('maxOutputTokens=64') == count
    sent=[json.loads(x) for x in (out/(stem+'-send.ndjson')).read_text().splitlines()]
    batch=[json.loads(x) for x in p.read_text().splitlines()]
    assert len(sent)==len(batch)
    for r,s in zip(batch,sent):
        assert s['forwardedToNative'] and s['sdkPromptSha256']==r['promptSha256']
        assert all(s[k]==v for k,v in r['inputIdentity'].items())
    sessions.append(dict(session=stem, evals=count, nativeTerminals=count, cleanupConfirmed=True, followups=0))
input_violations = []
approved_manifest={(x['arm'],x['language'],x['fixtureId']):x for x in json.loads((out/'input-manifest.json').read_text())}
for row in rows:
    frozen = expected[(row['language'], row['fixtureId'])]
    assert row['answer'] == frozen['answer']
    if row['question'] != frozen['question']:
        input_violations.append(dict(arm=row['arm'], language=row['language'], fixture=row['fixtureId'], expectedQuestion=frozen['question'], actualQuestion=row['question']))
    assert row['expectedStatuses'] == frozen['expectedStatuses']
    assert row['expectedDecision'] == frozen['expectedDecision'] and row['answeredContext'] == frozen['context']
    assert row['runtimeError'] is None and row['nativeTerminal'] == 'native-terminated'
    assert hashlib.sha256(row['prompt'].encode()).hexdigest() == row['promptSha256']
    approved = approved_manifest[row['arm'],row['language'],row['fixtureId']]
    assert row['inputIdentity'] == approved
    assert row['promptSha256'] == row['submittedPromptSha256'] == approved['promptSha256']
    ids = list(frozen['catalog'])
    if row['arm'] == 'A2':
        statuses, decision = candidate(row['raw'], ids)
        assert row['productionAdmission'] is None
        assert row['experimentalAssessmentDecision'] == decision
        assert row['experimentalAssessmentValid'] == (decision != 'FAILURE')
        assert row['declaredSchemaCompliant'] == (decision != 'FAILURE')
    else:
        decision = row['productionAdmission']
        assert row['experimentalAssessmentValid'] is None and row['experimentalAssessmentDecision'] is None
        metric = raw_measure(row['raw'], ids)
        assert row['declaredSchemaCompliant'] == metric['schema_compliant']
        assert row['rawContractCompliant'] == metric['raw_contract_compliant']
        obj = json.loads(row['raw'])
        statuses = {i: 'missing' if i in obj['missing_points'] else 'supplied' for i in ids} if decision != 'FAILURE' else {}
    assert row['observedStatuses'] == statuses
    exact = len(statuses) == len(ids) and all(statuses[i] in frozen['expectedStatuses'][i] for i in ids)
    assert row['exactComponentCorrect'] == exact
    assert row['decisionAgreement'] == (decision == frozen['expectedDecision'])
    assert row['falseAchieved'] == (decision == 'ACHIEVED' and frozen['expectedDecision'] == 'GENERATE')
    assert row['unnecessaryGenerate'] == (decision == 'GENERATE' and frozen['expectedDecision'] == 'ACHIEVED')
    row['componentCorrectCount'] = sum(statuses.get(i) in frozen['expectedStatuses'][i] for i in ids)
    row['componentCount'] = len(ids)
    mandatory_missing={i for i in ids if frozen['expectedStatuses'][i]==['missing']}
    allowed_missing={i for i in ids if 'missing' in frozen['expectedStatuses'][i]}
    row['missingSetExact']=bool(statuses) and mandatory_missing<=set(row['missing'])<=allowed_missing
    row['conservativeMissingToAmbiguous']=[i for i in mandatory_missing if statuses.get(i)=='ambiguous']
    row['incorrectSuppliedRecomputed'] = [i for i in ids if statuses.get(i) == 'supplied' and 'supplied' not in frozen['expectedStatuses'][i]]
    assert row['incorrectSupplied'] == row['incorrectSuppliedRecomputed']
    assert row['missing'] == [i for i in ids if statuses.get(i) == 'missing']
    assert row['ambiguous'] == [i for i in ids if statuses.get(i) == 'ambiguous']

def summarize(selected):
    a = [x for x in selected if x['arm'] == 'A1']; b = [x for x in selected if x['arm'] == 'A2']
    result = {}
    for arm, group in [('A1', a), ('A2', b)]:
        result[arm] = dict(cases=len(group), declaredSchemaCompliant=sum(x['declaredSchemaCompliant'] for x in group),
            productionAdmissionNonFailure=sum(x['productionAdmission'] != 'FAILURE' for x in group) if arm == 'A1' else None,
            rawContractCompliant=sum(x['rawContractCompliant'] for x in group) if arm == 'A1' else None,
            experimentalAssessmentValid=sum(x['experimentalAssessmentValid'] for x in group) if arm == 'A2' else None,
            decisionAgreement=sum(x['decisionAgreement'] for x in group), exactComponentCases=sum(x['exactComponentCorrect'] for x in group),
            componentsCorrect=sum(x['componentCorrectCount'] for x in group), componentsTotal=sum(x['componentCount'] for x in group),
            incorrectSupplied=sum(len(x['incorrectSupplied']) for x in group), missingSetExact=sum(x['missingSetExact'] for x in group), conservativeMissingToAmbiguous=sum(len(x['conservativeMissingToAmbiguous']) for x in group), falseAchieved=sum(x['falseAchieved'] for x in group),
            unnecessaryGenerate=sum(x['unnecessaryGenerate'] for x in group),
            missingClassifications=sum(len(x['missing']) for x in group), ambiguousClassifications=sum(len(x['ambiguous']) for x in group),
            requestBoundaryMedianMs=statistics.median(x['requestBoundaryMs'] for x in group))
    am = result['A1']['requestBoundaryMedianMs']; bm = result['A2']['requestBoundaryMedianMs']
    result['latency'] = dict(medianDifferenceMs=bm-am, medianChangePercent=(bm/am-1)*100)
    return result

pairs = []
for frozen in protocol:
    lang, fixture = frozen['language'], frozen['fixtureId']
    if ('A1', lang, fixture) not in index:
        assert ('A2', lang, fixture) not in index
        continue
    a = index['A1', lang, fixture]; b = index['A2', lang, fixture]
    assert a['effective'] == b['effective'] and a['question'] == b['question'] and a['answer'] == b['answer'] and a['answeredContext'] == b['answeredContext']
    pairs.append(dict(language=lang, fixture=fixture, expectedDecision=frozen['expectedDecision'], expectedStatuses=frozen['expectedStatuses'],
        A1=dict(decision=a['productionAdmission'], statuses=a['observedStatuses'], exact=a['exactComponentCorrect'], ms=a['requestBoundaryMs']),
        A2=dict(decision=b['experimentalAssessmentDecision'], statuses=b['observedStatuses'], exact=b['exactComponentCorrect'], ms=b['requestBoundaryMs']),
        latencyDifferenceMs=b['requestBoundaryMs']-a['requestBoundaryMs'], latencyChangePercent=(b['requestBoundaryMs']/a['requestBoundaryMs']-1)*100,
        newFalseAchieved=b['falseAchieved'] and not a['falseAchieved'], missingSetExactA1=a['missingSetExact'], missingSetExactA2=b['missingSetExact'], conservativeMissingToAmbiguous=b['conservativeMissingToAmbiguous']))
assert not input_violations
assert len(pairs)*2==len(rows)
comparison = dict(experimentValid=True, validMatchedPairs=len(pairs), excludedPrimaryCalls=0, excludedHistoricalCalls=24, inputViolations=input_violations,
    summary=summarize(rows), byLanguage={lang:summarize([x for x in rows if x['language']==lang]) for lang in sorted({x['language'] for x in rows})}, pairs=pairs,
    sessions=sessions, nativeRequests=len(rows), followupRequests=0, optionalExtraPairs=0,
    measurement='SystemClock before strict checked repo.request through Finished and strict native-terminal confirmation; includes Conversation setup/reset, excludes session GPU initialization and final cleanup. EVAL-only, not respondent end-to-end latency.',
    metricValidator='A1 uses AST-extracted pure corrected Step2E raw_measure, without historical side effects. A2 independently checks raw duplicate-aware complete finite schema/status object. Neither establishes every native schema keyword.',
    classification=json.loads((out/'candidate-review.json').read_text())['classification'] if (out/'candidate-review.json').exists() else 'PENDING_REVIEW')
(out/'comparison.json').write_text(json.dumps(comparison,indent=2,ensure_ascii=False)+'\n')
print(json.dumps(comparison['summary'],indent=2));print('All current valid inputs, outputs, pair metrics and runtime checks passed. Historical Step3 outputs excluded.')
