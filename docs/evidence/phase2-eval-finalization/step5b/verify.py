"""Verify submission evidence against the owning historical source and artifact stage."""
from pathlib import Path
import hashlib,json,subprocess,re
root=Path(__file__).resolve().parents[4]
out=Path(__file__).resolve().parent

def sha(p): return hashlib.sha256(p.read_bytes()).hexdigest()
def read(p): return json.loads(p.read_text())
def records(p,pattern): return [json.loads(l) for f in p.glob(pattern) for l in f.read_text().splitlines()]

def verify():
 initial=read(out/'initial-identities.json')
 for p,h in initial['evidenceHashes'].items(): assert sha(root/p)==h,p
 assert subprocess.check_output(['git','diff',initial['head'],'--name-only','--','app/src/main','app/build.gradle.kts','gradle','nativelib'],cwd=root,text=True)==''
 main=(root/'app/src/main/kotlin/com/negi/survey/slm/LiteRtLM.kt').read_text()
 fmt=(root/'app/src/main/kotlin/com/negi/survey/slm/ExperimentalEvalFormat.kt').read_text()
 assert 'MAX_OUTPUT_TOKENS_PER_REQUEST = 64' in main and 'outputTokenCap' not in fmt
 assert 'maxOutputTokens.coerceIn(1, MAX_OUTPUT_TOKENS_PER_REQUEST)' in main
 a=root/'docs/evidence/phase2-evidence-assessment/step4b';b=root/'docs/evidence/phase2-semantic-contract/step5a'
 older={}
 for name,field in [('phase2-evidence-assessment/step4b','previousEvidenceSha256'),('phase2-semantic-contract/step5a','priorFiles')]:
  baseline=json.loads((root/'docs/evidence'/name/'baseline.json').read_text())
  for path,h in baseline[field].items(): assert sha(root/path)==h,path
  older[name]=len(baseline[field])
 counts={};sourceCounts={};runtimeCount=0;fixtureSource=(root/'app/src/testShared/kotlin/com/negi/survey/FollowupSemanticFixtures.kt').read_text()
 for label,p,cap,arms in [('A3',a,256,{'A1','A3'}),('B1',b,64,{'B0','B1'})]:
  counts[label]=0
  for line in (p/'SHA256SUMS').read_text().splitlines():
   h,name=line.split(None,1);assert sha(p/name)==h,(label,name);counts[label]+=1
  manifest={(r['arm'],r['language'],r['fixtureId']):r for r in read(p/'input-manifest.json')}
  assert len(manifest)==(16 if label=='A3' else 8)
  assert all(r['answer'] in fixtureSource for r in manifest.values())
  rows=records(p,'*-results.ndjson');sends=records(p,'pilot*-send.ndjson')
  assert len(rows)==len(sends)==2 and {r['arm'] for r in rows}==arms
  for r in rows:
   expected=manifest[r['arm'],r['language'],r['fixtureId']]
   sent=next(s for s in sends if s['arm']==r['arm'])
   assert r['inputIdentity']==expected and all(sent[k]==v for k,v in expected.items())
   assert sent['forwardedToNative'] and expected['effective']['requestOutputTokenCap']==cap
   assert r['promptSha256']==r['submittedPromptSha256']==sent['sdkPromptSha256']==expected['promptSha256']
   assert r['nativeTerminal']=='native-terminated' and r['runtimeError'] is None
  for f in p.glob('*-runtime.txt'):
   s=f.read_text();assert 'CONFIRMED native-terminal' in s and 'CONFIRMED terminal-cleanup' in s and 'REUSED terminal-cleanup CONFIRMED' in s
   assert 'fallback=PROHIBITED' in s and not any(t in s for t in ['STOP ','UNCONFIRMED','FAILED terminal-cleanup','phase=FOLLOWUP'])
   runtimeCount+=1
  sources=read(p/'validated-source-identities.json');sourceCounts[label]=len(sources)
  for path,h in sources.items():
   snapshot=p/'executed-source'/path
   assert sha(snapshot if label=='A3' and snapshot.exists() else root/path)==h,(label,path)
  assert (p/'candidate-stop.json').exists()
 aRows={r['arm']:r for r in records(a,'*-results.ndjson')}
 assert [aRows[k]['requestBoundaryMs'] for k in ['A1','A3']]==[13592,16468]
 raw=json.loads(aRows['A3']['raw'])['components']
 assert {k:v['status'] for k,v in raw.items()}=={'animals':'missing','feeding_frequency':'supplied'}
 assert raw['animals']['evidence'] and aRows['A3']['experimentalAssessmentDecision']=='FAILURE'
 assert aRows['A3']['assessmentError']=='Missing requires empty evidence'
 bRows={r['arm']:r for r in records(b,'*-results.ndjson')}
 assert [bRows[k]['requestBoundaryMs'] for k in ['B0','B1']]==[13690,15999]
 assert all(r['falseAchieved'] and r['incorrectSupplied']==['animals'] and r['observedStatuses']['feeding_frequency']=='supplied' for r in bRows.values())
 aArtifacts=read(a/'apk-identities.json');aInstalled=read(a/'installed-apk-identities.json')
 assert list(aInstalled.values())==[v['sha256'] for v in aArtifacts.values()]
 bArtifacts=read(b/'apk-identities.json')
 for path,v in bArtifacts.items(): assert sha(root/path)==v['sha256'],path
 v=read(out/'validation.json');assert v['integratedJvm']=={'tests':731,'failures':0,'errors':0,'skipped':0}
 assert v['jvmRuns']==v['lintRuns']==1 and v['lintSeverityCounts']=={'Warning':86}
 assert runtimeCount==4
 return {'historicalFilesUnchanged':len(initial['evidenceHashes']),'priorBaselineFilesVerified':older,'checksumEntries':counts,'owningSourceIdentities':sourceCounts,
         'historicalA3ArtifactIdentity':'saved build and installed hash records agree; binaries at reused output paths are not claimed as historical A3 artifacts',
         'currentB1ApksRehashed':2,'realModelEvals':4,'newInference':0,'confirmedNativeTerminals':4,'confirmedSessionCleanups':4,
         'followups':0,'productionDiff':False,'productionOutputCap':64,'experimental256SeamRetained':False,
         'A3':'REJECTED; invalid assessment, not semantic improvement','B1':'REJECTED; false ACHIEVED remains',
         'integratedJvmTests':731,'lintErrors':0,'lintWarnings':86,'blockingFindings':[]}

if __name__=='__main__': print(json.dumps(verify(),indent=2))
