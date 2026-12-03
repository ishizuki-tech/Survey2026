from pathlib import Path
import json,re,datetime,statistics
from decimal import Decimal
out=Path(__file__).resolve().parent
original=out.parent / "step2"
records=[];sessions=[]
def raw_measure(raw,ids):
 try:
  class NumericLiteral(str): pass
  def reject_constant(value): raise ValueError('Non-JSON numeric constant: '+value)
  obj=json.loads(raw,parse_int=NumericLiteral,parse_float=NumericLiteral,parse_constant=reject_constant)
  json_valid=True
 except (ValueError,TypeError):
  obj=None;json_valid=False
 valid=isinstance(obj,dict);keys=['score','missing_points','followup_needed']
 required=valid and all(k in obj for k in keys)
 score=obj.get('score') if valid else None;flag=obj.get('followup_needed') if valid else None;points=obj.get('missing_points') if valid else None
 # NumericLiteral subclasses str; only exact decoder strings are JSON strings.
 string_values=[x for x in points if type(x) is str] if isinstance(points,list) else []
 strings=isinstance(points,list) and len(points)==len(string_values)
 unknown=[x for x in string_values if x not in ids]
 duplicate=[x for x in dict.fromkeys(string_values) if string_values.count(x)>1]
 extra=sorted(set(obj)-set(keys)) if valid else []
 numeric=Decimal(score) if isinstance(score,NumericLiteral) else None
 schema_integer=numeric is not None and numeric.is_finite() and numeric==numeric.to_integral_value()
 schema_bounds=schema_integer and Decimal(1)<=numeric<=Decimal(100)
 raw_integer=bool(schema_integer and isinstance(score,NumericLiteral) and
  '.' not in score and Decimal(-2147483648)<=numeric<=Decimal(2147483647))
 raw_bounds=raw_integer and Decimal(1)<=numeric<=Decimal(100)
 common=bool(valid and required and type(flag)==bool and strings and not unknown and not extra)
 return dict(json_valid=json_valid,strict_json_object=valid,markdown_fence=raw.strip().startswith('```'),required_fields=required,
  schema_integer_type=schema_integer,schema_integer_bounds=schema_bounds,raw_integer_type=raw_integer,raw_integer_bounds=raw_bounds,
  boolean_type=type(flag)==bool,string_array_type=strings,unknown_ids=unknown,duplicate_ids=duplicate,extra_properties=extra,
  schema_compliant=bool(common and schema_bounds),raw_contract_compliant=bool(common and raw_bounds),canonical_ids_valid=bool(strings and not unknown and not duplicate))

for invalid in ['{"score":NaN}', '{"score":Infinity}', '{"score":01}', 'not json']:
 assert not raw_measure(invalid,['animals'])['json_valid'],invalid

numeric_results=[]
for case in json.loads((out.parent/'step2b'/'numeric-cases.json').read_text()):
 raw='{'+('"score":'+case['score']+',' if case['score'] is not None else '')+'"missing_points":[],"followup_needed":false}'
 result=raw_measure(raw,['animals'])
 assert result['schema_compliant']==case['schema'],raw
 assert result['raw_contract_compliant']==case['raw'],raw
 numeric_results.append(dict(score_literal=case['score'],**result))
(out/'numeric-results.json').write_text(json.dumps(numeric_results,indent=2)+'\n')
array_results=[]
for case in json.loads((out/'array-cases.json').read_text()):
 raw='{"score":95,"missing_points":'+case['missingPointsRaw']+',"followup_needed":false}'
 result=raw_measure(raw,['animals','feeding_frequency'])
 metrics={'stringArrayType':result['string_array_type'],'unknownIds':result['unknown_ids'],
  'duplicateIds':result['duplicate_ids'],'schemaCompliant':result['schema_compliant'],
  'rawContractCompliant':result['raw_contract_compliant']}
 assert metrics==case['expected'],(case['id'],metrics,case['expected'])
 array_results.append(dict(id=case['id'],**metrics))
(out/'python-array-results.json').write_text(json.dumps(array_results,indent=2)+'\n')
kotlin_results=out/'kotlin-array-results.json'
if kotlin_results.exists():
 assert json.loads(kotlin_results.read_text())==array_results,'Kotlin/Python array metrics disagree'

for file in sorted(original.glob('*-results.ndjson')):
 stem=file.name.removesuffix('-results.ndjson');rows=[json.loads(x) for x in file.read_text().splitlines()]
 timeline=(original/(stem+'-timeline.txt')).read_text();runtime=(original/(stem+'-runtime.txt')).read_text()
 begins={};phase_latencies=[]
 for line in timeline.splitlines():
  m=re.match(r'\d+-\d+ (\d+:\d+:\d+\.\d+)',line)
  if not m:continue
  t=datetime.datetime.strptime(m[1],'%H:%M:%S.%f')
  for phase in ['EVAL','FOLLOWUP']:
   if 'BEGIN request phase='+phase in line:begins[phase]=t
   elif 'CONFIRMED request phase='+phase in line:
    phase_latencies.append({'phase':phase,'ms':round((t-begins.pop(phase)).total_seconds()*1000)})
 eval_ms=iter(x['ms'] for x in phase_latencies if x['phase']=='EVAL');fu_ms=iter(x['ms'] for x in phase_latencies if x['phase']=='FOLLOWUP')
 for row in rows:
  arm='A1' if row['runtime']['constrainedEval'] else 'A0';node=row['nodeId']
  ids={'Q14b':['animals','feeding_frequency'],'Q15':['seed_source','source_reason'],'Q16':['sale_destination','destination_reason']}[node]
  measure=raw_measure(row['rawEval'],ids)
  exact=row['expectedMissingIdsMatch']
  component_ok=exact if exact is not None else bool(row['requiredMissingIdsMatch'] and row['allowedMissingIdsMatch'])
  records.append({'arm':arm,'language':row['expectedLanguage'],'fixture':row['fixtureId'],'source':'../step2/'+file.name,'raw':row['rawEval'],'raw_contract':measure,'policy':row['productionPolicyDecision'],'expected':row['expectedPolicyDecision'],'decision_match':row['expectedDecisionMatch'],'expected_missing_ids':row['expectedMissingIds'],'required_missing_ids':row['requiredMissingIds'],'allowed_missing_ids':row['allowedMissingIds'],'canonical_missing':row['canonicalMissingPoints'],'component_correct':component_ok,'false_achieved':row['productionPolicyDecision']=='ACHIEVED' and row['expectedPolicyDecision']=='GENERATE','unnecessary_followup':row['unnecessaryFollowup'],'followup':row['acceptedFollowup'],'eval_boundary_ms':next(eval_ms),'followup_boundary_ms':next(fu_ms) if row['productionPolicyDecision']=='GENERATE' else None,'tokens':None})
 sessions.append({'stem':stem,'eval_calls':len(rows),'followup_calls':sum(x['phase']=='FOLLOWUP' for x in phase_latencies),'native_terminals':runtime.count('CONFIRMED native-terminal'),'cleanup_confirmed':'CONFIRMED terminal-cleanup' in runtime,'cleanup_reused':'REUSED terminal-cleanup CONFIRMED' in runtime,'unsafe':any(x in runtime for x in ['STOP ','UNCONFIRMED','FAILED terminal-cleanup'])})
summary={}
for arm in ['A0','A1']:
 rows=[x for x in records if x['arm']==arm]
 summary[arm]={'evals':len(rows),'schema_compliant':sum(x['raw_contract']['schema_compliant'] for x in rows),'raw_contract_compliant':sum(x['raw_contract']['raw_contract_compliant'] for x in rows),'canonical_ids_valid':sum(x['raw_contract']['canonical_ids_valid'] for x in rows),'decision_matches':sum(x['decision_match'] for x in rows),'component_correct':sum(x['component_correct'] for x in rows),'false_achieved':sum(x['false_achieved'] for x in rows),'unnecessary_followup':sum(x['unnecessary_followup'] for x in rows),'followup_calls':sum(x['followup'] is not None for x in rows),'eval_boundary_median_ms':statistics.median(x['eval_boundary_ms'] for x in rows)}
pairs=[]
for a in [x for x in records if x['arm']=='A0']:
 b=next(x for x in records if x['arm']=='A1' and x['fixture']==a['fixture'] and x['language']==a['language'])
 pairs.append({'language':a['language'],'fixture':a['fixture'],'A0':a['policy'],'A1':b['policy'],'A0_schema':a['raw_contract']['schema_compliant'],'A1_schema':b['raw_contract']['schema_compliant'],'new_false_achieved':b['false_achieved'] and not a['false_achieved'],'eval_difference_ms':b['eval_boundary_ms']-a['eval_boundary_ms']})
a=summary['A0']['eval_boundary_median_ms'];b=summary['A1']['eval_boundary_median_ms']
d={'measurement':'Logcat BEGIN request -> CONFIRMED request; includes Conversation setup and repository/native terminal repair; not native-only timing. No token counter provided.','summary':summary,'latency':{'median_difference_ms':b-a,'median_increase_percent':100*(b-a)/a,'threshold_percent':20},'pairs':pairs,'sessions':sessions,'records':records}
(out/'comparison.json').write_text(json.dumps(d,ensure_ascii=False,indent=2)+'\n')
print(json.dumps({k:d[k] for k in ['summary','latency','pairs']},ensure_ascii=False,indent=2))

prior=json.loads((original/'comparison.json').read_text())
relationship={"original":"../step2/comparison.json","corrected":"comparison.json","original_raw_records":len(records),"numeric_vectors":len(numeric_results),"array_vectors":len(array_results),"prior_corrected":"../step2b/comparison.json","unchanged_original_aggregate_fields":True}
for arm in ['A0','A1']:
 for key,value in prior['summary'][arm].items():
  assert summary[arm][key]==value,(arm,key)
assert prior['latency']==d['latency']
(out/'analysis-relationship.json').write_text(json.dumps(relationship,indent=2)+'\n')

prior_b=json.loads((out.parent/'step2b'/'comparison.json').read_text())
assert prior_b['summary']==summary
assert prior_b['latency']==d['latency']
