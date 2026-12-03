from pathlib import Path
import json,re,datetime,statistics,hashlib,xml.etree.ElementTree as E
out=Path(__file__).resolve().parent
records=[];sessions=[]
def raw_measure(raw,ids):
 try: obj=json.loads(raw)
 except (ValueError,TypeError):obj=None
 valid=isinstance(obj,dict);keys=['score','missing_points','followup_needed']
 required=valid and all(k in obj for k in keys)
 score=obj.get('score') if valid else None;flag=obj.get('followup_needed') if valid else None;points=obj.get('missing_points') if valid else None
 strings=isinstance(points,list) and all(isinstance(x,str) for x in points)
 unknown=[x for x in points if x not in ids] if strings else []
 duplicate=sorted({x for x in points if points.count(x)>1}) if strings else []
 extra=sorted(set(obj)-set(keys)) if valid else []
 types={'score_integer':type(score)==int,'followup_boolean':type(flag)==bool,'missing_string_array':strings}
 bounded=type(score)==int and 1<=score<=100
 return dict(strict_json_object=valid,markdown_fence=raw.strip().startswith('```'),required_fields=required,types=types,integer_bounds=bounded,unknown_ids=unknown,duplicate_ids=duplicate,extra_properties=extra,schema_compliant=bool(valid and required and all(types.values()) and bounded and not unknown and not extra),canonical_ids_valid=bool(strings and not unknown and not duplicate))
for file in sorted(out.glob('*-results.ndjson')):
 stem=file.name.removesuffix('-results.ndjson');rows=[json.loads(x) for x in file.read_text().splitlines()]
 timeline=(out/(stem+'-timeline.txt')).read_text();runtime=(out/(stem+'-runtime.txt')).read_text()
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
  records.append({'arm':arm,'language':row['expectedLanguage'],'fixture':row['fixtureId'],'source':file.name,'raw':row['rawEval'],'raw_contract':measure,'policy':row['productionPolicyDecision'],'expected':row['expectedPolicyDecision'],'decision_match':row['expectedDecisionMatch'],'expected_missing_ids':row['expectedMissingIds'],'required_missing_ids':row['requiredMissingIds'],'allowed_missing_ids':row['allowedMissingIds'],'canonical_missing':row['canonicalMissingPoints'],'component_correct':component_ok,'false_achieved':row['productionPolicyDecision']=='ACHIEVED' and row['expectedPolicyDecision']=='GENERATE','unnecessary_followup':row['unnecessaryFollowup'],'followup':row['acceptedFollowup'],'eval_boundary_ms':next(eval_ms),'followup_boundary_ms':next(fu_ms) if row['productionPolicyDecision']=='GENERATE' else None,'tokens':None})
 sessions.append({'stem':stem,'eval_calls':len(rows),'followup_calls':sum(x['phase']=='FOLLOWUP' for x in phase_latencies),'native_terminals':runtime.count('CONFIRMED native-terminal'),'cleanup_confirmed':'CONFIRMED terminal-cleanup' in runtime,'cleanup_reused':'REUSED terminal-cleanup CONFIRMED' in runtime,'unsafe':any(x in runtime for x in ['STOP ','UNCONFIRMED','FAILED terminal-cleanup'])})
summary={}
for arm in ['A0','A1']:
 rows=[x for x in records if x['arm']==arm]
 summary[arm]={'evals':len(rows),'schema_compliant':sum(x['raw_contract']['schema_compliant'] for x in rows),'canonical_ids_valid':sum(x['raw_contract']['canonical_ids_valid'] for x in rows),'decision_matches':sum(x['decision_match'] for x in rows),'component_correct':sum(x['component_correct'] for x in rows),'false_achieved':sum(x['false_achieved'] for x in rows),'unnecessary_followup':sum(x['unnecessary_followup'] for x in rows),'followup_calls':sum(x['followup'] is not None for x in rows),'eval_boundary_median_ms':statistics.median(x['eval_boundary_ms'] for x in rows)}
pairs=[]
for a in [x for x in records if x['arm']=='A0']:
 b=next(x for x in records if x['arm']=='A1' and x['fixture']==a['fixture'] and x['language']==a['language'])
 pairs.append({'language':a['language'],'fixture':a['fixture'],'A0':a['policy'],'A1':b['policy'],'A0_schema':a['raw_contract']['schema_compliant'],'A1_schema':b['raw_contract']['schema_compliant'],'new_false_achieved':b['false_achieved'] and not a['false_achieved'],'eval_difference_ms':b['eval_boundary_ms']-a['eval_boundary_ms']})
a=summary['A0']['eval_boundary_median_ms'];b=summary['A1']['eval_boundary_median_ms']
d={'measurement':'Logcat BEGIN request -> CONFIRMED request; includes Conversation setup and repository/native terminal repair; not native-only timing. No token counter provided.','summary':summary,'latency':{'median_difference_ms':b-a,'median_increase_percent':100*(b-a)/a,'threshold_percent':20},'pairs':pairs,'sessions':sessions,'records':records}
(out/'comparison.json').write_text(json.dumps(d,ensure_ascii=False,indent=2)+'\n')
print(json.dumps({k:d[k] for k in ['summary','latency','pairs']},ensure_ascii=False,indent=2))
