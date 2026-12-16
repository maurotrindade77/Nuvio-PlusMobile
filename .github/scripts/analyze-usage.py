"""Cross-check the downloaded lab artifacts. Emit only numeric aggregates and synthetic letters."""
import json
import re
import sys
from pathlib import Path
from statistics import median


def load(path):
    return [json.loads(line) for line in path.read_text().splitlines()]


def report(folder):
    case = folder.name
    rows=load(folder/"sessions.jsonl")
    origins=load(folder/"server.jsonl")
    assert len({r["request"] for r in origins})==len(origins)
    trials=[]
    for beta in (12,13):
        sessions=[row for row in rows if row["beta"]==beta]
        result=dict(case=case,beta=beta,count=len(sessions))
        totals=dict(A=0,B=0,credited=0,ordered=0,matchingSource=0,matchingOrigin=0,cancelled=0,requests=0,
                    immediate=0,reopened=0,reopenedPreserved=0,stale=0,committed=0,partial=0)
        if beta==13:
            totals.update(dict(C=0,D=0,traceable=0,completeIds=0,closed=0,exact=0,unmatchedBytes=0,
                               unmatchedRequests=0,partiallyRead=0,partialDelta=0,confirmedPending=0))
        observed=[]
        worst=0
        gaps=[]
        bounds=[]
        delta=[]
        for r in sessions:
            start=r["step"]
            items={v["request"]:v for v in origins if (v["beta"],v["step"])==(beta,start)}
            src="Studio A" if r["letter"] in "ACEGIK" else "Studio B"
            f=r["final"]
            e=r["credited"]
            after=r["reopened"]
            if not items and case!="kill":
                raise ValueError("missing origin")
            for k in "AB":
                assert sum(v[k] for v in items.values())==r[k],(case,start,k)
                totals[k]+=r[k]
            totals["cancelled"]+=sum(v["cancelled"] for v in items.values())
            totals["requests"]+=len(items)
            totals["credited"]+=e
            totals["ordered"]+=r["order"]
            totals["matchingOrigin"]+=f.get("source")==src and f.get("title")==r["letter"]
            totals["matchingSource"]+=e==r["B"]
            totals["committed"]+=f.get("E")==e and f.get("title")==r["letter"]
            totals["immediate"]+=r["immediate"].get("total")==f.get("total")
            totals["reopened"]+=after.get("total")==f.get("total")
            totals["partial"]+=bool(after.get("partial"))
            totals["reopenedPreserved"]+=after.get("total",0)>=r["checkpoint"].get("total",0)
            totals["stale"]+=after.get("total",0)<r["checkpoint"].get("total",0)
            delta.append(r["B"]-e)
            if beta==12: continue
            messages=(folder/f"trace-{start}.txt").read_text().splitlines()
            reads=[(int(m[1]),int(m[2])) for x in messages if (m:=re.search(r" body .* request=(\d+) C=(\d+)",x)) and int(m[1]) in items]
            assert len(set(k for k,v in reads))==len(reads)
            available=dict(reads)
            unmatched=set(items)-set(available)
            totals["unmatchedRequests"]+=len(unmatched)
            totals["unmatchedBytes"]+=sum(items[n]["B"] for n in unmatched)
            totals["partiallyRead"]+=sum(v!=items[n]["B"] for n,v in reads)
            totals["partialDelta"]+=sum(items[n]["B"]-v for n,v in reads)
            assert sum(available.values())==(r["C"] or 0)
            totals["C"]+=r["C"] or 0
            totals["D"]+=r["observedD"] or 0
            totals["completeIds"]+=bool(items) and not unmatched
            totals["traceable"]+=r["C"] is not None
            totals["closed"]+=r["closed"] and not f.get("active")
            totals["exact"]+=r["C"]==r["observedD"]==e==f.get("E")==after.get("E")
            pending=max(0,(r["observedD"] or 0)-e)
            totals["confirmedPending"]+=pending
            worst=max(worst,pending)
            # Logcat includes the next process. Restrict the last write to the
            # exact sequence on disk after the abrupt stop, before reopening.
            stamps=[int(x.split()[0][2:]) for x in messages if " progress " in x or " body " in x]
            seq=f.get("seq")
            commits=[int(x.split()[0][2:]) for x in messages if f" commit seq={seq} " in x]
            following=[int(x.split()[0][2:]) for x in messages if seq and f" commit seq={seq+1} " in x]
            if pending and commits and stamps:
                gaps.append(max(stamps)-max(commits))
                if following: bounds.append(min(following)-max(commits))
            if case=="kill":
                observed.append([start,r["B"],r["C"],r["observedD"],e,pending,after.get("partial")])
        result.update(totals)
        result.update(worstGap=max(delta),medianGap=median(delta),last=sessions[-1]["final"].get("recent"))
        if observed: result.update(worstPending=worst,observedWindowMs=max(gaps,default=None),nextProcessBoundMs=max(bounds,default=None),windows=gaps,kill=observed)
        trials.append(result)
    return trials


if __name__=="__main__":
    print(json.dumps([r for name in sys.argv[1:] for r in report(Path(name))],indent=2))
