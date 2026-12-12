#!/usr/bin/env python3
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.
"""
Acceptance test for ON-DEVICE speaker enrollment: is it at least as good as the pre-registered prototype?

Reproduces the device pipeline (speaker_ondevice.py == SpeakerEnroll.kt) from the owner's same 5 enrollment takes
(PREREG: 001/005/011/022/026), each presented as a captured take (the bench stage-1 stream: 2 s pre / 1 s post at a
-70 dBFS floor), with the BUNDLED assets (livekit model, cohort-v1.f32, noise-v1.pcm), then scores, with both the
prototype (holdout/scripts/spk.py Verifier, imported) and the on-device enrollment:
  A  the 9 held-out owner takes through the room window path (1.5 s ending at stage 1's peak) -- must be 9/9;
  B  the held-out owner takes in every stored stage-3 condition (clean, att12, snr10/5, far10/5);
  C  every real room trigger the holdout scored (roomscan 49 h t1 triggers + A>=0.60 events, held-out 22 h t1
     triggers), re-embedded from the room WAVs -- rejections must be >= the prototype's;
  D  the stored impostor sets (household near-misses, LibriSpeech / DiPCo test speakers, TTS clean / far);
  E  implicit enrollment (SpeakerProfiles.withImplicit): the profile after adapting on the 9 held-out owner wakes
     plus any room trigger that would pass with the +2.0 margin, re-scored on C and D.
Scores and counts only; outputs (OWNER-SPECIFIC) go to <research>/stage3/ondevice/, never into the repository.

Usage: <research>/stage3/venv/bin/python -I tools/wake/check_ondevice_enrollment.py --research <wake-research>
"""
import argparse
import importlib.util
import json
import sys
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
sys.path.insert(0, str(HERE))
import speaker_ondevice as D  # noqa: E402

ASSETS = REPO / "app" / "src" / "main" / "assets" / "wake"
IMPLICIT_MARGIN = 2.0     # SpeakerProfiles.IMPLICIT_MARGIN
IMPLICIT_CAP = 40         # SpeakerProfiles.IMPLICIT_CAP
S6_STAGE1 = 0.60
IMPOSTOR_SETS = ("household", "libri_test", "dipco_test", "tts_clean", "tts_far")
CONDS = ("clean", "att12", "snr10", "snr5", "far10", "far5")


def load_research(research):
    sys.path.insert(0, str(research / "holdout" / "scripts"))
    import spk  # noqa: E402  (the pre-registered prototype, imported -- not copied)
    spec = importlib.util.spec_from_file_location("s2common", research / "stage2" / "scripts" / "common.py")
    s2 = importlib.util.module_from_spec(spec)
    sys.path.insert(0, str(research / "bench" / "scripts"))
    spec.loader.exec_module(s2)
    return spk, s2


def owner_takes(research, s2):
    """{item: (int16 take as stage 1 saw it, bench livekit trace)} for every owner 'hey jarvis' take."""
    # allow_pickle: the bench's own local score file (an object array of file names), as owner_peakwin.py loads it.
    z = np.load(research / "bench" / "scores" / "owner_hey_jarvis.livekit.npz", allow_pickle=True)
    s, f = z["A_livekit__score"], z["A_livekit__file"]
    out = {}
    for fi, p in enumerate(z["files"]):
        stream, _ = s2.stream_audio("owner_hey_jarvis", fi, p)
        out[Path(str(p)).stem] = (stream, s[f == fi])
    return out


def enroll(v, takes, lk, noise):
    rows, info, trace_diff = [], [], 0.0
    for k, item in enumerate(v.enroll):
        stream, bench_trace = takes[item]
        tr = lk.trace(stream)
        n = min(len(tr), len(bench_trace))
        trace_diff = max(trace_diff, float(np.abs(np.array(tr[:n]) - bench_trace[:n]).max()))
        got = D.peak_window(stream, tr)
        assert not isinstance(got, str), (item, got)
        w, peak, end = got
        info.append({"take": item[-3:], "stage1_peak": round(peak, 3), "window_s": round(len(w) / D.SR, 3)})
        rows.append([v.emb(c) for c in D.augment(w, k, noise)])
    ordered = [r[0] for r in rows] + [c for r in rows for c in r[1:]]   # spk.py order: cleans, then snr10/far10 pairs
    return np.array(ordered), info, trace_diff


def peak_windows(items, takes, lk):
    out = {}
    for item in items:
        stream, _ = takes[item]
        tr = lk.trace(stream)
        k = int(np.argmax(tr)); end = (k + 1) * D.STEP
        x = stream.astype(np.float32) / 32768.0
        out[item] = (x[max(0, end - D.WINDOW): end], float(tr[k]))
    return out


def room_sets(spk, research):
    """[(tag, key, stage1 peak, window)] for every room trigger and A>=0.60 event the holdout scored."""
    sets = []
    for tag, wd in (("room49", research / "roomscan" / "work"), ("holdout", research / "holdout" / "work")):
        files = json.load(open(wd / "files.json"))
        T = json.load(open(wd / "triggers.json"))
        rows = [{"key": f"t{r['id']}", "fi": r["fi"], "t_peak": r["t_peak"], "peak": r["peak"]} for r in T["rows"]]
        a60 = json.load(open(research / "holdout" / "work" / f"a60_{tag}.json"))
        rows += [{"key": f"a60_{j}", "fi": e["fi"], "t_peak": e["t_peak"], "peak": e.get("peak", 1.0)}
                 for j, e in enumerate(a60)]
        wins = spk.windows_for(wd, rows, files)
        sets += [(tag, r["key"], float(r["peak"]), wins[r["key"]]) for r in rows]
    return sets


def counts(scores, thr=D.THRESHOLD):
    s = np.asarray(scores)
    return {"n": int(len(s)), "accepted": int((s >= thr).sum()), "rejected": int((s < thr).sum())}


def compare(name, proto, dev):
    return {"set": name, "prototype": counts(proto), "ondevice": counts(dev),
            "decision_flips": int(((np.asarray(proto) >= D.THRESHOLD) != (np.asarray(dev) >= D.THRESHOLD)).sum())}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--research", required=True, type=Path)
    a = ap.parse_args()
    research = a.research.resolve()
    out_dir = research / "stage3" / "ondevice"
    if out_dir == REPO or REPO in out_dir.parents:
        sys.exit("refusing to write owner data inside the repository")
    spk, s2 = load_research(research)
    v = spk.Verifier()
    assert abs(spk.THR - D.THRESHOLD) < 1e-12

    cohort = D.load_cohort(ASSETS / "speaker" / "cohort-v1.f32")
    assert np.array_equal(D.unit(cohort), v.C), "bundled cohort differs from the prototype's"
    noise = D.load_noise(ASSETS / "speaker" / "noise-v1.pcm")
    lk = D.LiveKit(ASSETS / "livekit" / "hey_jarvis.onnx")
    takes = owner_takes(research, s2)

    rows, enroll_info, trace_diff = enroll(v, takes, lk, noise)
    dev = D.Profile(rows, cohort)
    proto = v.score_emb
    res = {"threshold": D.THRESHOLD, "enroll_takes": enroll_info, "stage1_mirror_vs_bench_max_abs": trace_diff,
           "enrollment_rows": int(len(rows)), "tables": []}

    # A: held-out owner takes through the room window path.
    pw = peak_windows(v.heldout, takes, lk)
    embA = {it: v.emb(w) for it, (w, _) in pw.items()}
    a_proto = [proto(embA[it]) for it in v.heldout]
    a_dev = [float(dev.score(embA[it])) for it in v.heldout]
    res["tables"].append(compare("A owner held-out, room window path", a_proto, a_dev))
    res["A_scores"] = [{"take": it[-3:], "stage1": round(pw[it][1], 3), "prototype": round(p, 2), "ondevice": round(d, 2)}
                       for it, p, d in zip(v.heldout, a_proto, a_dev)]

    # B: stored stage-3 condition embeddings of the held-out takes.
    for c in CONDS:
        idx = [i for it in v.heldout for i in v.ix[(it, c)]]
        res["tables"].append(compare(f"B owner held-out {c}", [proto(v.E[i]) for i in idx],
                                     [float(dev.score(v.E[i])) for i in idx]))

    # C: real room triggers, re-embedded from the room WAVs.
    S = json.load(open(research / "holdout" / "work" / "spk_scores.json"))
    room = room_sets(spk, research)
    embC = np.array([v.emb(w) for (_, _, _, w) in room])
    c_proto = np.array([proto(e) for e in embC])
    stored = np.array([S[tag][key]["score"] for (tag, key, _, _) in room])
    res["C_prototype_rescore_vs_spk_scores_max_abs"] = float(np.abs(c_proto - stored).max())
    c_dev = dev.score(embC)
    for name, sel in (("C room49 t1 triggers", lambda t, k: t == "room49" and k.startswith("t")),
                      ("C room49 A>=0.60 events", lambda t, k: t == "room49" and k.startswith("a60")),
                      ("C holdout t1 triggers", lambda t, k: t == "holdout" and k.startswith("t")),
                      ("C holdout A>=0.60 events", lambda t, k: t == "holdout" and k.startswith("a60")),
                      ("C all room windows", lambda t, k: True)):
        m = np.array([sel(t, k) for (t, k, _, _) in room])
        if m.any():
            res["tables"].append(compare(name, c_proto[m], c_dev[m]))
    res["C_max_score"] = {"prototype": round(float(c_proto.max()), 3), "ondevice": round(float(c_dev.max()), 3)}

    # D: stored impostor sets.
    for sname in IMPOSTOR_SETS:
        idx = [i for i, m in enumerate(v.meta) if m["set"] == sname]
        res["tables"].append(compare(f"D {sname}", [proto(v.E[i]) for i in idx], dev.score(v.E[idx])))

    # E: implicit enrollment after the 9 held-out owner wakes + any S6 room event passing with the margin.
    # Each adopted wake is padded exactly as on device (slot 5 + n: clean + snr10 + far10 embeddings).
    adopt = [pw[it][0] for it, d in zip(v.heldout, a_dev) if d >= D.THRESHOLD + IMPLICIT_MARGIN]
    s6 = np.array([p >= S6_STAGE1 for (_, _, p, _) in room])
    room_adapt = [room[i][3] for i in np.flatnonzero(s6 & (c_dev >= D.THRESHOLD + IMPLICIT_MARGIN))]
    adopt = (adopt + room_adapt)[-IMPLICIT_CAP:]
    implicit = [v.emb(c) for n, w in enumerate(adopt) for c in D.augment(w, D.TAKES + n, noise)]
    adapted = D.Profile(np.vstack([rows] + ([np.array(implicit)] if implicit else [])), cohort)
    res["E_implicit_added"] = {"owner_wakes": len(adopt) - len(room_adapt), "room_events": len(room_adapt),
                               "rows": len(implicit)}
    res["tables"].append(compare("E adapted: all room windows", c_proto, adapted.score(embC)))
    for sname in IMPOSTOR_SETS:
        idx = [i for i, m in enumerate(v.meta) if m["set"] == sname]
        res["tables"].append(compare(f"E adapted: {sname}", [proto(v.E[i]) for i in idx], adapted.score(v.E[idx])))
    hc = [i for it in v.heldout for c in CONDS for i in v.ix[(it, c)]]
    res["tables"].append(compare("E adapted: owner held-out all conditions", [proto(v.E[i]) for i in hc],
                                 adapted.score(v.E[hc])))

    tab = {t["set"]: t for t in res["tables"]}
    a = tab["A owner held-out, room window path"]
    c = tab["C all room windows"]
    res["verdict"] = {
        "owner_heldout_clean_accepts": f"{a['ondevice']['accepted']}/{a['ondevice']['n']} "
                                       f"(prototype {a['prototype']['accepted']}/{a['prototype']['n']})",
        "room_rejected": f"{c['ondevice']['rejected']}/{c['ondevice']['n']} (prototype {c['prototype']['rejected']})",
        "pass": bool(a["ondevice"]["accepted"] == a["ondevice"]["n"] >= 9
                     and c["ondevice"]["rejected"] >= c["prototype"]["rejected"]),
    }
    out_dir.mkdir(parents=True, exist_ok=True)
    json.dump(res, open(out_dir / "check_ondevice_enrollment.json", "w"), indent=1)
    lines = ["| set | n | prototype accept | on-device accept | flips |", "|---|---|---|---|---|"]
    lines += [f"| {t['set']} | {t['prototype']['n']} | {t['prototype']['accepted']} | {t['ondevice']['accepted']} | "
              f"{t['decision_flips']} |" for t in res["tables"]]
    (out_dir / "check_ondevice_enrollment.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))
    print(json.dumps({k: res[k] for k in ("enroll_takes", "stage1_mirror_vs_bench_max_abs",
                                          "C_prototype_rescore_vs_spk_scores_max_abs", "C_max_score",
                                          "E_implicit_added", "verdict")}, indent=1))
    print("A scores:", res["A_scores"])
    sys.exit(0 if res["verdict"]["pass"] else 1)


if __name__ == "__main__":
    main()
