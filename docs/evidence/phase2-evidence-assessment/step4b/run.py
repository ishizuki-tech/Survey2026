from pathlib import Path
import subprocess,json,sys,time
root=Path('/private/tmp/Survey2026-ai-evidence-assessment');out=root/'docs/evidence/phase2-evidence-assessment/step4b'
serial='55191JEBF03764';pkg='com.negi.survey.local.issue98'
def adb(*a,check=True):return subprocess.run(['adb','-s',serial,*a],capture_output=True,check=check).stdout
arm,lang,label,ids=sys.argv[1:];expected=ids.split(',');run='evidence4b_'+arm+'_'+lang+'_'+label+'_20261203fast';stem=label+'-'+arm+'-'+lang
assert arm in ['A1','A3'] and lang in ['en','sw']
for path,digest in json.loads((out/'validated-source-identities.json').read_text()).items():
 assert __import__('hashlib').sha256((root/path).read_bytes()).hexdigest()==digest, 'STOP source drift'
assert json.loads((out/'pre-inference-gate.json').read_text())['pass']
previous=sum(len(json.loads(p.read_text())['expected']) for p in out.glob('*-command.json'))
assert previous+len(expected)<=16
assert not (out/'candidate-stop.json').exists(), 'Candidate already stopped'
assert not (out/(stem+'-command.json')).exists()
assert subprocess.run(['adb','-s',serial,'shell','run-as',pkg,'test','-e','files/evidence_assessment_step4b/'+run+'.ndjson'],capture_output=True).returncode==1
policy=adb('shell','dumpsys','window','policy').decode();assert ('mIsShowing=false' in policy or 'showing=false' in policy) and 'interactiveState=INTERACTIVE_STATE_AWAKE' in policy
before=adb('exec-out','run-as',pkg,'cat','files/issue98-runtime.txt');assert before.rstrip().endswith(b'REUSED terminal-cleanup CONFIRMED')
config='survey_config10.yaml' if lang=='en' else 'survey_config_sw_10.yaml'
cmd=['adb','-s',serial,'shell','am','instrument','-w','-r','-e','clearPackageData','false','-e','useTestStorageService','false','-e','class','com.negi.survey.screens.ComponentAssessmentInstrumentationTest#assessment_only','-e','ISSUE98_STRICT_RUNTIME','true','-e','ACCELERATOR','GPU','-e','configAsset',config,'-e','FIXTURE_LANGUAGE',lang,'-e','FIXTURE_IDS',ids,'-e','EVIDENCE_EXPERIMENT','true','-e','COMPONENT_ARM',arm,'-e','RESULT_RUN_ID',run,pkg+'.test/androidx.test.runner.AndroidJUnitRunner']
(out/(stem+'-command.json')).write_text(json.dumps({'argv':cmd,'expected':expected,'previousPrimaryCalls':previous},indent=2)+'\n')
log=open('/private/tmp/'+run+'-logcat.txt','wb');logger=subprocess.Popen(['adb','-s',serial,'logcat','-v','threadtime','-T','1'],stdout=log)
print('START',stem,flush=True);start=time.monotonic();failure=None
try:r=subprocess.run(cmd,capture_output=True,timeout=900);(out/(stem+'-instrumentation.txt')).write_bytes(r.stdout+r.stderr)
except BaseException as e:failure=e
finally:logger.terminate();logger.wait();log.close()
raw=adb('exec-out','run-as',pkg,'cat','files/evidence_assessment_step4b/'+run+'.ndjson',check=False);(out/(stem+'-results.ndjson')).write_bytes(raw)
after=adb('exec-out','run-as',pkg,'cat','files/issue98-runtime.txt',check=False);assert after.startswith(before)
runtime=after[len(before):];(out/(stem+'-runtime.txt')).write_bytes(runtime)
lines=Path('/private/tmp/'+run+'-logcat.txt').read_text(errors='replace').splitlines()
selected=[x for x in lines if any(s in x for s in ['Issue98Runtime','ComponentAssessment','sendMessageAsync','Created the LLGuidance','LLGuidance constraint','constrained decoding','AndroidRuntime','Fatal signal','maxOutputToken'])]
(out/(stem+'-timeline.txt')).write_text('\n'.join(selected)+'\n')
if failure:raise failure
rows=[json.loads(x) for x in raw.splitlines()]
for x in rows:print(x['fixtureId'],x['productionAdmission'] or x['experimentalAssessmentDecision'],x['raw'],'ms',x['requestBoundaryMs'],flush=True)
assert r.returncode==0 and b'OK (1 test)' in r.stdout,'STOP instrumentation failure'
assert len(rows)==len(expected) and set(x['fixtureId'] for x in rows)==set(expected)
protocol={(x['language'],x['fixtureId']):x for x in json.loads((out/'frozen-protocol.json').read_text())}
manifest={(x['arm'],x['language'],x['fixtureId']):x for x in json.loads((out/'input-manifest.json').read_text())}
sent=adb('exec-out','run-as',pkg,'cat','files/evidence_assessment_step4b/'+run+'-send.ndjson',check=False)
(out/(stem+'-send.ndjson')).write_bytes(sent)
submissions=[json.loads(x) for x in sent.splitlines()]
assert len(submissions)==len(rows)
for row,submitted in zip(rows,submissions):
 approved=manifest[row['arm'],row['language'],row['fixtureId']]
 assert row['inputIdentity']==approved and row['prompt']==submitted['prompt']==approved['prompt']
 assert row['promptSha256']==row['submittedPromptSha256']==submitted['sdkPromptSha256']==approved['promptSha256']
 assert submitted['forwardedToNative'] and all(submitted[k]==v for k,v in approved.items())
assert all(x['question'] and x['question']==protocol[lang,x['fixtureId']]['question'] and x['answer']==protocol[lang,x['fixtureId']]['answer'] and x['expectedStatuses']==protocol[lang,x['fixtureId']]['expectedStatuses'] for x in rows), 'STOP input integrity failure; preserve evidence and do not retry'
assert all(x['language']==lang and x['arm']==arm and x['effective']['strictGpu'] and x['effective']['configAsset']==config and x['nativeTerminal']=='native-terminated' and x['runtimeError'] is None for x in rows)
assert b'CONFIRMED terminal-cleanup' in runtime and b'REUSED terminal-cleanup CONFIRMED' in runtime
assert not any(s in runtime for s in [b'STOP ',b'UNCONFIRMED',b'FAILED terminal-cleanup'])
assert runtime.count(b'BEGIN component-request')==len(expected)
assert runtime.count(b'CONFIRMED native-terminal')==len(expected)
assert b'phase=FOLLOWUP' not in runtime
print('SAFE_COMPLETION',stem,'evals',len(rows),'followups',0,'wall',round(time.monotonic()-start,2),flush=True)

assert all(x['effective']['requestOutputTokenCap']==256 for x in rows)
assert all(x['declaredSchemaCompliant'] and x['rawContractCompliant'] is not False for x in rows), 'STOP structure'
if arm == 'A3':
 problems=[x['fixtureId'] for x in rows if not x['experimentalAssessmentValid'] or not x['exactComponentCorrect'] or not x['decisionAgreement']]
 if problems:
  (out/'candidate-stop.json').write_text(json.dumps({'reason':'Confirmed A3 assessment failure','fixtures':problems,'run':run},indent=2)+'\n')
  print('CANDIDATE_REJECTED',problems,flush=True)
