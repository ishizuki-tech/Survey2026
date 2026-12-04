"""Read-only verification of executed snapshots, retained source, and preserved evidence."""
from pathlib import Path
import hashlib,json,subprocess,xml.etree.ElementTree as ET
root=Path(__file__).resolve().parents[4]
out=Path(__file__).resolve().parent

def sha(path): return hashlib.sha256(path.read_bytes()).hexdigest()

def verify():
 baseline=json.loads((out/'baseline.json').read_text())
 assert subprocess.check_output(['git','rev-parse','HEAD'],cwd=root,text=True).strip()==baseline['head']
 for p,h in baseline['previousEvidenceSha256'].items(): assert sha(root/p)==h,p
 sources=json.loads((out/'validated-source-identities.json').read_text())
 for p,h in sources.items():
  snapshot=out/'executed-source'/p
  assert sha(snapshot if snapshot.exists() else root/p)==h,p
 retention=json.loads((out/'retention.json').read_text())
 for p in retention['restoredTrackedSourceFiles']:
  assert (root/p).read_bytes()==subprocess.check_output(['git','show','HEAD:'+p],cwd=root),p
 for p,v in json.loads((out/'apk-identities.json').read_text()).items():
  assert sha(root/p)==v['sha256'] and (root/p).stat().st_size==v['bytes'],p
 manifest={(r['arm'],r['language'],r['fixtureId']):r for r in json.loads((out/'input-manifest.json').read_text())}
 assert len(manifest)==16
 rows=[json.loads(l) for f in out.glob('*-results.ndjson') for l in f.read_text().splitlines()]
 sends=[json.loads(l) for f in out.glob('*-send.ndjson') if f.name!='preflight-send.ndjson' for l in f.read_text().splitlines()]
 assert len(rows)==len(sends)==2
 for r,s in zip(sorted(rows,key=lambda x:x['arm']),sorted(sends,key=lambda x:x['arm'])):
  a=manifest[r['arm'],r['language'],r['fixtureId']]
  assert r['inputIdentity']==a and all(s[k]==v for k,v in a.items())
  assert s['forwardedToNative'] and a['effective']['requestOutputTokenCap']==256
  assert r['promptSha256']==r['submittedPromptSha256']==s['sdkPromptSha256']==a['promptSha256']
  assert r['nativeTerminal']=='native-terminated' and r['runtimeError'] is None
 runtimes=[f.read_text() for f in out.glob('*-runtime.txt')]
 assert len(runtimes)==2
 assert all('CONFIRMED terminal-cleanup' in t and 'REUSED terminal-cleanup CONFIRMED' in t and
            'CONFIRMED native-terminal' in t and 'fallback=PROHIBITED' in t and
            not any(x in t for x in ['STOP ','UNCONFIRMED','FAILED terminal-cleanup','phase=FOLLOWUP']) for t in runtimes)
 a3=next(r for r in rows if r['arm']=='A3')
 assert a3['experimentalAssessmentDecision']=='FAILURE' and a3['assessmentError']=='Missing requires empty evidence'
 assert (out/'candidate-stop.json').exists()
 for line in (out/'SHA256SUMS').read_text().splitlines():
  h,p=line.split(None,1);assert sha(out/p)==h,p
 return {'previousEvidenceFilesUnchanged':len(baseline['previousEvidenceSha256']),
         'executedSourceFilesVerified':len(sources),'executedApksVerified':2,
         'restoredTrackedSourceFiles':len(retention['restoredTrackedSourceFiles']),
         'plannedRequests':16,'actualEvals':2,'actualSdkSends':2,'nativeTerminals':2,
         'confirmedSessionCleanups':2,'followups':0,'candidateRejected':True,'retainedProductionDiff':False}

if __name__=='__main__': print(json.dumps(verify(),indent=2))
