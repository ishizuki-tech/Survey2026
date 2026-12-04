"""Read-only independent submission checks; never rerun inference or rewrite historical evidence."""
from pathlib import Path
import json, hashlib, statistics, subprocess, re, zipfile
root=Path(__file__).resolve().parents[4]
out=Path(__file__).resolve().parent
base=out.parent
sha=lambda p:hashlib.sha256(p.read_bytes()).hexdigest()
load=lambda p:json.loads(p.read_text())
checks={}
for stage in ['step3','step3ab']:
    p=base/stage
    result=subprocess.run(['shasum','-a','256','-c','SHA256SUMS'],cwd=p,capture_output=True,text=True)
    assert result.returncode==0,result.stdout+result.stderr
    checks[stage+'ChecksumEntries']=len(result.stdout.splitlines())
initial=load(out/'initial-identities.json')
assert all(sha(root/p)==v for p,v in initial.items())
checks['initialSourceAndEvidenceFilesUnchanged']=len(initial)
valid=base/'step3ab'; invalid=base/'step3'
current=load(valid/'validated-source-identities.json')
assert all(sha(root/p)==v for p,v in current.items())
checks['validatedSourceFilesApplicable']=len(current)
for name in ['app.apk','test.apk']:
    p=Path('/private/tmp/component3-executed-apks')/name
    expected=next(x['sha256'] for x in load(invalid/'artifact-versions.json') if x['path']==str(p))
    assert p.exists() and sha(p)==expected
checks['preservedInvalidRunApksVerified']=2
prior=load(invalid/'historical-evidence-identities.json')
assert all(sha(root/path)==digest for path,digest in prior.items())
checks['referencedPriorEvidenceHashesVerified']=len(prior)
snapshots=list((invalid/'executed-source').rglob('*.kt'))
for p in snapshots:
    original=str(p.relative_to(invalid/'executed-source'))
    assert sha(p)==load(invalid/'source-identities.json')[original]
checks['invalidExecutedSourceSnapshotsVerified']=len(snapshots)
for path, record in load(valid/'final-apk-identities.json').items():
    assert sha(root/path)==record['sha256'] and (root/path).stat().st_size==record['bytes']
checks['validRunApksVerified']=2
for path, record in load(valid/'production-exclusion.json').items():
    p=Path(path) if path.startswith('/') else root/path
    assert sha(p)==record['sha256']
    with zipfile.ZipFile(p) as z:
        dex=[z.read(n) for n in z.namelist() if n.endswith('.dex')]
        for marker in ['ComponentAssessmentInputs','ComponentAssessmentSendCapture','ComponentAssessmentInputInstrumentationTest','ComponentAssessmentContract','ComponentAssessmentFixtures','ComponentAssessmentDecision','ComponentAssessmentCatalogTest','ComponentAssessmentContractTest','ComponentAssessmentInstrumentationTest']:
            assert not any(marker.encode() in d for d in dex)
checks['productionApkExclusionVerified']=2
historical=[json.loads(line) for p in invalid.glob('*-results.ndjson') for line in p.read_text().splitlines()]
assert len(historical)==24 and all(x['question']=='' for x in historical)
assert load(invalid/'comparison.json')['validMatchedPairs']==0
checks['historicalInvalidCallsExcluded']=24
manifest=load(valid/'input-manifest.json'); approved={(x['arm'],x['language'],x['fixtureId']):x for x in manifest}
assert len(approved)==24
frozen={(x['language'],x['fixtureId']):x for x in load(valid/'frozen-protocol.json')}
configs={}
for lang,asset in [('en','survey_config10.yaml'),('sw','survey_config_sw_10.yaml')]:
    text=subprocess.check_output(['ruby','-ryaml','-rjson','-e','puts JSON.generate(YAML.load_file(ARGV[0]))',str(root/'app/src/main/assets'/asset)],text=True)
    configs[lang]=json.loads(text)
fixture_source=(root/'app/src/testShared/kotlin/com/negi/survey/FollowupSemanticFixtures.kt').read_text()
records=[];sessions=[]
for file in sorted(valid.glob('*-results.ndjson')):
    stem=file.name.removesuffix('-results.ndjson')
    rows=[json.loads(line) for line in file.read_text().splitlines()]
    sent=[json.loads(line) for line in (valid/(stem+'-send.ndjson')).read_text().splitlines()]
    assert len(rows)==len(sent)
    runtime=(valid/(stem+'-runtime.txt')).read_text()
    assert runtime.count('CONFIRMED native-terminal')==len(rows)
    assert 'CONFIRMED terminal-cleanup' in runtime and runtime.rstrip().endswith('REUSED terminal-cleanup CONFIRMED')
    assert not any(x in runtime for x in ['UNCONFIRMED','STOP ','phase=FOLLOWUP'])
    sessions.append(stem)
    for r,s in zip(rows,sent):
        a=approved[r['arm'],r['language'],r['fixtureId']];f=frozen[r['language'],r['fixtureId']]
        assert r['inputIdentity']==a and all(s[k]==v for k,v in a.items()) and s['forwardedToNative']
        assert r['prompt']==s['prompt']==a['prompt']
        h=hashlib.sha256(r['prompt'].encode()).hexdigest()
        assert h==r['promptSha256']==r['submittedPromptSha256']==s['sdkPromptSha256']==a['promptSha256']
        assert r['question']==f['question'] and r['answer']==f['answer'] and r['answeredContext']==''
        assert r['question'] and r['answer'] and r['answer'] in fixture_source
        assert r['expectedStatuses']==f['expectedStatuses'] and r['expectedDecision']==f['expectedDecision']
        cfg=configs[r['language']];node=next(n for n in cfg['graph']['nodes'] if n['id']==r['nodeId'])
        assert node['question']==r['question']
        assert {x['id']:x['text'] for x in node['required_component_catalog']}==a['catalog']==f['catalog']
        assert sha(root/'app/src/main/assets'/a['configAsset'])==a['configSha256']
        assert not any(x in r['prompt'] for x in [r['fixtureId'],'expectedDecision','expectedStatuses'])
        assert r['nativeTerminal']=='native-terminated' and r['runtimeError'] is None
        obj=json.loads(r['raw'])
        if r['arm']=='A2':
            assert set(obj)=={'components'} and set(obj['components'])==set(a['catalog'])
            statuses=obj['components'];decision='ACHIEVED' if all(x=='supplied' for x in statuses.values()) else 'GENERATE'
            assert r['experimentalAssessmentValid'] and r['productionAdmission'] is None
            assert r['experimentalAssessmentDecision']==decision
        else:
            statuses={i:'missing' if i in obj['missing_points'] else 'supplied' for i in a['catalog']}
            decision=r['productionAdmission'];assert r['experimentalAssessmentDecision'] is None
        assert statuses==r['observedStatuses']
        exact=all(statuses[i] in f['expectedStatuses'][i] for i in statuses)
        records.append(dict(arm=r['arm'],language=r['language'],fixture=r['fixtureId'],decision=decision,expected=f['expectedDecision'],exact=exact,ms=r['requestBoundaryMs']))
assert len(records)==24 and len(sessions)==8
summary={}
for arm in ['A1','A2']:
    group=[r for r in records if r['arm']==arm]
    summary[arm]=dict(cases=len(group),decisionAgreement=sum(r['decision']==r['expected'] for r in group),exactComponentAgreement=sum(r['exact'] for r in group),falseAchieved=sum(r['decision']=='ACHIEVED' and r['expected']=='GENERATE' for r in group),medianMs=statistics.median(r['ms'] for r in group))
assert summary['A1']==dict(cases=12,decisionAgreement=9,exactComponentAgreement=9,falseAchieved=3,medianMs=11430)
assert summary['A2']==dict(cases=12,decisionAgreement=9,exactComponentAgreement=8,falseAchieved=3,medianMs=7452)
for key,expected in [('Q14b_PARTIAL_ANIMALS',('ACHIEVED','GENERATE')),('Q14b_PARTIAL_FREQUENCY',('ACHIEVED','ACHIEVED')),('Q15_PARTIAL_REASON',('ACHIEVED','ACHIEVED')),('Q15_PARTIAL',('GENERATE','ACHIEVED'))]:
    decisions=tuple(next(r['decision'] for r in records if r['arm']==arm and r['language']=='sw' and r['fixture']==key) for arm in ['A1','A2'])
    assert decisions==expected
assert all(r['decision']==r['expected'] for r in records if r['language']=='en' or r['fixture'].endswith('_COMPLETE'))
checks.update(summary=summary,validMatchedPairs=12,validEvals=24,nativeTerminals=24,confirmedCleanups=8,followups=0,latencyReductionPercent=(1-7452/11430)*100)
validation=load(valid/'final-validation.json');assert validation['tests']==724 and not any(validation[k] for k in ['failures','errors','skipped']) and validation['lint']['Error']==0
assert 'OK (15 tests)' in (valid/'preflight3-android.txt').read_text()
assert len(load(valid/'input-manifest.json'))==24
assert load(valid/'candidate-review.json')['classification']=='PHASE2_COMPONENT_ASSESSMENT_REJECTED'
checks['completedValidationApplicable']=True
checks['newInferenceOrBuilds']=0
patterns=[rb'github_pat_[A-Za-z0-9_]{20,}',rb'gh[pousr]_[A-Za-z0-9]{20,}',rb'hf_[A-Za-z0-9]{20,}',rb'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----',rb'AKIA[A-Z0-9]{16}']
for p in list(base.rglob('*'))+list((root/'app/src').rglob('ComponentAssessment*.kt')):
    if not p.is_file():continue
    data=p.read_bytes();assert b'\x00' not in data, str(p)
    assert not any(re.search(pattern,data) for pattern in patterns),str(p)
checks['credentialAndBinaryScan']='PASS; fixture answers are synthetic source literals; no private respondent records found'
assert not subprocess.check_output(['git','diff','--name-only'],cwd=root)
checks['blockingFindings']=[]
(out/'verification.json').write_text(json.dumps(checks,indent=2)+'\n')
print(json.dumps(checks,indent=2))
