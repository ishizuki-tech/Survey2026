"""Verify immutable sources, prior evidence, SDK identities, budget, and terminal safety."""
from pathlib import Path
import hashlib,json,subprocess
root=Path(__file__).resolve().parents[4]
out=Path(__file__).resolve().parent

def sha(p): return hashlib.sha256(p.read_bytes()).hexdigest()

def verify():
 baseline=json.loads((out/'baseline.json').read_text())
 assert subprocess.check_output(['git','rev-parse','HEAD'],cwd=root,text=True).strip()==baseline['head']
 for p,h in baseline['priorFiles'].items(): assert sha(root/p)==h,p
 sources=json.loads((out/'validated-source-identities.json').read_text())
 for p,h in sources.items(): assert sha(root/p)==h,p
 assert subprocess.check_output(['git','diff','--name-only','HEAD','--','app/src/main','gradle/libs.versions.toml'],cwd=root,text=True)==''
 artifacts=json.loads((out/'apk-identities.json').read_text())
 for p,v in artifacts.items(): assert sha(root/p)==v['sha256'],p
 assert list(json.loads((out/'installed-apk-identities.json').read_text()).values())==[v['sha256'] for v in artifacts.values()]
 manifest={(r['arm'],r['language'],r['fixtureId']):r for r in json.loads((out/'input-manifest.json').read_text())}
 assert len(manifest)==8
 protocol=json.loads((out/'frozen-protocol.json').read_text())
 for f in protocol['fixtures']:
  a=manifest['B0',f['language'],f['fixtureId']];b=manifest['B1',f['language'],f['fixtureId']]
  for k in ['question','answer','language','nodeId','effective','answeredContext']: assert a[k]==b[k]==f[k]
  assert a['catalog']==f['catalog']
  assert b['catalog']==(a['catalog']|{'animals':protocol['candidate'][f['language']]})
  assert a['schema']==b['schema']
  assert a['prompt'].replace('\n- animals: '+a['catalog']['animals'],'\n- animals: '+b['catalog']['animals'])==b['prompt']
 rows=sorted([json.loads(l) for f in out.glob('*-results.ndjson') for l in f.read_text().splitlines()],key=lambda r:r['arm'])
 sends=sorted([json.loads(l) for f in out.glob('*-send.ndjson') if f.name!='preflight-send.ndjson' for l in f.read_text().splitlines()],key=lambda r:r['arm'])
 assert len(rows)==len(sends)==2
 for row,sent in zip(rows,sends):
  a=manifest[row['arm'],row['language'],row['fixtureId']]
  assert row['inputIdentity']==a and all(sent[k]==v for k,v in a.items())
  assert sent['forwardedToNative'] and a['effective']['requestOutputTokenCap']==64
  assert row['promptSha256']==row['submittedPromptSha256']==sent['sdkPromptSha256']==a['promptSha256']
  assert row['nativeTerminal']=='native-terminated' and row['runtimeError'] is None
  assert row['falseAchieved'] and not row['exactComponentCorrect'] and row['incorrectSupplied']==['animals']
  assert row['declaredSchemaCompliant'] and row['rawContractCompliant']
 runtime=[f.read_text() for f in out.glob('*-runtime.txt')]
 assert len(runtime)==2
 assert all('CONFIRMED native-terminal' in r and 'CONFIRMED terminal-cleanup' in r and 'REUSED terminal-cleanup CONFIRMED' in r and
            'fallback=PROHIBITED' in r and not any(s in r for s in ['STOP ','UNCONFIRMED','FAILED terminal-cleanup','phase=FOLLOWUP']) for r in runtime)
 assert (out/'candidate-stop.json').exists()
 assert json.loads((out/'pre-inference-gate.json').read_text())['pass']
 commands=[json.loads(f.read_text()) for f in out.glob('*-command.json')]
 assert sum(len(c['expected']) for c in commands)==2
 for line in (out/'SHA256SUMS').read_text().splitlines():
  h,p=line.split(None,1);assert sha(out/p)==h,p
 return {'classification':'PHASE2_SEMANTIC_CANDIDATE_REJECTED','priorFilesUnchanged':len(baseline['priorFiles']),
         'verifiedSourceFiles':len(sources),'verifiedApks':len(artifacts),'focusedJvmReused':15,'newAndroidDryRunTests':1,
         'fullInputGateRequests':8,'evalCalls':2,'unusedEvals':6,'sdkCaptures':2,'nativeTerminals':2,'confirmedSessionCleanups':2,
         'followupCalls':0,'productionDiff':False,'sourceDrift':False}

if __name__=='__main__': print(json.dumps(verify(),indent=2))
