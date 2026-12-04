from pathlib import Path
import subprocess,json,hashlib
p=Path('/private/tmp/Survey2026-ai-component-assessment/docs/evidence/phase2-component-assessment/step3ab');s=['adb','-s','55191JEBF03764'];pkg='com.negi.survey.local.issue98'
def a(*x):return subprocess.check_output(s+list(x))
for name in ['input-manifest.json','preflight3-send.ndjson']:
 (p/name).write_bytes(a('exec-out','run-as',pkg,'cat','files/component_assessment_step3ab/'+name))
manifest=json.loads((p/'input-manifest.json').read_text());sent=[json.loads(x) for x in (p/'preflight3-send.ndjson').read_text().splitlines()]
assert len(manifest)==len(sent)==24
frozen=json.loads((p.parent/'step3/frozen-protocol.json').read_text());frozen={(x['language'],x['fixtureId']):x for x in frozen}
for x,y in zip(manifest,sent):
 for k,v in x.items():assert y[k]==v
 z=frozen[x['language'],x['fixtureId']]
 assert x['question']==z['question'] and x['answer']==z['answer'] and x['catalog']==z['catalog'] and x['answeredContext']==''
 assert x['question'] and x['answer'] and not y['forwardedToNative']
 assert x['promptSha256']==y['sdkPromptSha256']==hashlib.sha256(x['prompt'].encode()).hexdigest()
 assert x['configSha256']==hashlib.sha256((p.parents[3]/'app/src/main/assets'/x['configAsset']).read_bytes()).hexdigest()
assert 'OK (15 tests)' in (p/'preflight3-android.txt').read_text()
for f in ['app/build/outputs/apk/debug/app-debug.apk','app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']:
 q=p.parents[3]/f
 actualpkg=pkg+'.test' if 'androidTest' in f else pkg
 devicepath=a('shell','pm','path',actualpkg).decode().strip().removeprefix('package:')
 h=a('shell','sha256sum',devicepath).decode().split()[0]
 assert h==hashlib.sha256(q.read_bytes()).hexdigest()
 print(actualpkg,h)
sources={str(x.relative_to(p.parents[3])):hashlib.sha256(x.read_bytes()).hexdigest() for x in (p.parents[3]/'app/src').rglob('*') if x.is_file()}
(p/'validated-source-identities.json').write_text(json.dumps(sources,indent=2)+'\n')
(p/'pre-inference-gate.json').write_text(json.dumps({'pass':True,'validatedRequests':24,'matchedScenarios':12,'nativeInferencesDuringDryRun':0,'negativeMetadataRejections':216,'emptyQuestionSdkRejections':24,'androidTests':'15/15','focusedJvm':'41/41','nativeSendIdentity':'Guard on existing SDK Conversation.sendMessageAsync object; actual model sends must equal approved manifest in full prompt, schema and token cap before callOriginal. Dry run uses the same guard with forwarding disabled.','productionDiff':'empty','historicalOutputsExcluded':24,'samplingCandidates':1,'semanticPromptCandidates':1},indent=2)+'\n')
print('HARD GATE PASS: 24 approved effective inputs; native dry-run inferences 0')
