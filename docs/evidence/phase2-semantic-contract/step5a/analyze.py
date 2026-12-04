"""Derive matched metrics from the guarded EVAL-only records without replaying inference."""
from pathlib import Path
import json,statistics
out=Path(__file__).resolve().parent
rows=[json.loads(line) for f in out.glob('*-results.ndjson') for line in f.read_text().splitlines()]
records=[]
for row in rows:
 raw=json.loads(row['raw'])
 ids=list(row['inputIdentity']['catalog'])
 assert set(raw)=={'score','missing_points','followup_needed'}
 assert type(raw['score']) is int and type(raw['followup_needed']) is bool
 assert all(type(x) is str and x in ids for x in raw['missing_points'])
 expected=row['expectedStatuses']
 observed={id:'missing' if id in raw['missing_points'] else 'supplied' for id in ids}
 assert observed==row['observedStatuses']
 exact=all(observed[id] in expected[id] for id in ids)
 assert exact==row['exactComponentCorrect']
 records.append({k:row[k] for k in ['arm','language','fixtureId','raw','productionAdmission','expectedDecision','decisionAgreement','exactComponentCorrect','incorrectSupplied','falseAchieved','unnecessaryGenerate','declaredSchemaCompliant','rawContractCompliant','requestBoundaryMs','outputCharacters','outputUtf8Bytes','outputTokenCount','nativeTerminal','runtimeError']} | {'observedStatuses':observed,'expectedStatuses':expected})
summary={}
for arm in ['B0','B1']:
 rs=[r for r in records if r['arm']==arm]
 summary[arm]={'evals':len(rs),'exactComponentCorrect':sum(r['exactComponentCorrect'] for r in rs),'decisionAgreement':sum(r['decisionAgreement'] for r in rs),'incorrectSuppliedComponents':sum(len(r['incorrectSupplied']) for r in rs),'falseAchieved':sum(r['falseAchieved'] for r in rs),'unnecessaryGenerate':sum(r['unnecessaryGenerate'] for r in rs),'structuralValid':sum(r['declaredSchemaCompliant'] and r['rawContractCompliant'] for r in rs),'medianRequestBoundaryMs':statistics.median(r['requestBoundaryMs'] for r in rs) if rs else None}
pairs=[]
for key in sorted({(r['language'],r['fixtureId']) for r in records}):
 pair={r['arm']:r for r in records if (r['language'],r['fixtureId'])==key}
 if set(pair)!={'B0','B1'}:continue
 a=pair['B0'];b=pair['B1'];pairs.append({'language':key[0],'fixtureId':key[1],'B0':a['productionAdmission'],'B1':b['productionAdmission'],'B0exact':a['exactComponentCorrect'],'B1exact':b['exactComponentCorrect'],'differenceMs':b['requestBoundaryMs']-a['requestBoundaryMs'],'increasePercent':100*(b['requestBoundaryMs']/a['requestBoundaryMs']-1)})
failed=any(not r['exactComponentCorrect'] or not r['decisionAgreement'] for r in records if r['arm']=='B1')
if failed:classification='PHASE2_SEMANTIC_CANDIDATE_REJECTED'
elif len(rows)==8:
 classification='PHASE2_SEMANTIC_CANDIDATE_PROMISING' if any(not p['B0exact'] and p['B1exact'] for p in pairs) else 'PHASE2_SEMANTIC_BENEFIT_UNPROVEN'
else:classification='PHASE2_SEMANTIC_CANDIDATE_BLOCKED'
result={'classification':classification,'consumedEvals':len(rows),'maximumEvals':8,'followups':0,'summary':summary,'pairs':pairs,'records':records,'qualifiedLanguageDomainAcceptance':False,'actualOutputTokensMeasured':False}
(out/'comparison.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
print(json.dumps({k:result[k] for k in ['classification','consumedEvals','summary','pairs']},ensure_ascii=False,indent=2))
