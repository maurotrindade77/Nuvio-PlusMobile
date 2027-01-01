"""Validate the package trace before interpreting the first beta.12 control labels."""

BASE = "e587f98c3be77299605785fee2694bd6bb64d855"
CANDIDATE = "b5e24957741e8b330eb5e441b45668285addfb05"
OLD_LABEL = "f63143359c99eaada641b750dd525451481423f1"


def verified_labels(rows, samples):
    # Only the original b5e24957 comparison used beta.11 with the beta.10 JSONL label.
    if {row.get("revision") for row in rows} != {OLD_LABEL, CANDIDATE}:
        return rows
    if len(rows) != 80 or len(samples) != 80:
        raise ValueError("Incomplete package trace")
    result = []
    for index, (row, sample) in enumerate(zip(rows, samples)):
        iteration, slot = divmod(index, 4)
        control = slot in (0, 3)
        cold = iteration % 2 == 0
        package = "com.nuvio.plus.performance.beta11" if control else "com.nuvio.plus.performance.beta12"
        fields = sample.split()
        if (len(fields) != 8 or fields[:5] != [package, str(iteration), str(cold), str(row["ms"]), str(row["cpu"])]
                or row["revision"] != (OLD_LABEL if control else CANDIDATE)
                or row["mode"] != ("cold" if cold else "warm")
                or row["attempt"] != 2 * (iteration // 2) + (1 if slot < 2 else 2)):
            raise ValueError("Package trace and startup observations disagree")
        result.append(dict(row, revision=BASE) if control else row)
    print("b5e24957: verified all 80 raw package observations. Control is beta.11 (e587f98c), mislabeled f6314335 in JSONL.")
    return result

# Each pair pins the control independently of the names supplied by the recording.
from typing import NamedTuple


class Comparison(NamedTuple):
    control: int
    candidate: int
    revision: str
    digest: str

    first_beta28: bool = False
    candidate_suffix: str = ""
    control_suffix: str = ""

    def package(self, control):
        version = self.control if control else self.candidate
        suffix = "r2" if version == 28 and not self.first_beta28 else ""
        if control and self.control_suffix:
            suffix = self.control_suffix
        if not control and self.candidate_suffix:
            suffix = self.candidate_suffix
        return f"com.nuvio.plus.performance.beta{version}{suffix}"


BETA15 = Comparison(14, 15, "e4c62d573262dedc985cb1aed35eaebd6c6ce644",
                   "3368bed289cc5a4aa8b1ff25ae29c4f2c714c9f8d6683cf8815499f326d89353")

BETA16 = Comparison(15, 16, "5d007ceb33c510a72ec0641c2c7ee706d7bb8205",
                   "cb3b0784a65a294f7065f67382f3103d80273e56693b6f33ac2c2fe9aa5448f4")


BETA17 = Comparison(16, 17, "e7567bc4c2e417b049085b5e9cf13fd6a973158d",
                   "b6dc761659b3e6e9a3e480b5586feeea830bca8b778d0cf23f05faf372b7697d")


BETA18 = Comparison(17, 18, "2c835aaab5ad426ad739e90613ecae9e27d4d9a3",
                   "7573d8f70f90f7bba6d740cdd6a8ddadaa139415a156a548fe0b2808b6c4d64c")


BETA19 = Comparison(18, 19, "26187872ecb4593e130ea5cf98d0745c961deec7",
                   "9410a1e416801ce102568adceed44bab2d42d16521d3493d380a2202e1c1dbb6")


BETA20 = Comparison(19, 20, "5085f4c23811a8ddd0cdbe124262b94f26c99d20",
                   "1227b8ab608f2578f065a1ab166a53494b418a7e99bfef64d06b0b9c2c4c665c")


BETA21 = Comparison(20, 21, "bb17c7286cc7d0804f1c33d23df55442cb0b74b9",
                   "ce370380e6abb84f60375f451fa01f54c956748accb57915097e44e51e1abab7")


BETA22 = Comparison(21, 22, "0cc255f2d50f51f45e10230043eee67157b3849e",
                   "4c94b9e926aec6fb5438321dd6f66fe537cd63da8effe74642e632c5ac46614d")


BETA23 = Comparison(22, 23, "bb7f148f4bd672f1ba8e65c5ccce2ae4110409d2",
                   "e44774adac4ff10302385c83506aa3558514dd02077aba16811eaa5fb62b4a85")


BETA24 = Comparison(23, 24, "e21f6bbc8c1648a289f1c08f4c53d7d8fe70a417",
                   "94f0926a0547a9cd721deeec8efc5831f1ed78507d971af42adc9f4282b2a5bf")


BETA25 = Comparison(24, 25, "57e076d20a3f1923e2ee5fd15498528b71cbd408",
                   "7944f7370b53c2502e8af89b58905c8f08ce9f4bcbd36e88d6b2a9050e6a319e")


BETA26 = Comparison(25, 26, "57c8cd26cfbe5a738896f0ef7f2b96183c79fe2e",
                   "afdb824bdbf90431b4da5eb9213692fdcac55bb0a14c2a541ec03a14f8923475")


BETA27 = Comparison(26, 27, "7d47bcc7b359e01a1f392b464573a66b61e19d38",
                   "6f6f825dfc0e03c0574e3a51ffe115c3ecac7065aa5b5ac7920863dae7e558f8")


BETA28_CONTROL = "486fab0bf129a676b2e827952e8678846d476572"
BETA28_DIGEST = "51b974d6d6c43033da50bdf6e47748994883b48da6defdfa085d0dc2d7973e9a"
BETA28 = Comparison(27, 28, BETA28_CONTROL, BETA28_DIGEST)
BETA29 = Comparison(28, 29, "ca979a607f5e2138c3b1e55e311584961de6c838",
                   "e443084b53cd0e6b55ad00f21c97d62529437ae39cc49d04f85d41da960a83a8")


BETA29R2 = Comparison(29, 29, "e2a5b729738240a567079a10cd2803836bb2a227",
                   "cedc632b87d593649cf4155c7185e759acf66119f1e0abcb2ab9e789af5e8e1c",
                   candidate_suffix="r2")


BETA30 = Comparison(29, 30, "cb7910ec98c256f1927204771bef8d097871a86f",
                   "c48f3109a1c15642e7ed5c77f0372aa2cba8f768472c117d4a397fb306d52712",
                   control_suffix="r2")


BETA31 = Comparison(30, 31, "db2e364dd59d765f662ea2ff7ebfa18d75051499",
                   "ac248a83f565a106ce46d30fe3f5a9012555f387285ee93102ce3c954c396455")


BETA32 = Comparison(31, 32, "5db7e6e944671ef2675d652fc719025fc738bd90",
                   "37a26a57e511f6a84afbc09ec8112e4f419193f1111866c8f73d9eae55965ed5")


TRIAL = Comparison(32, 33, "661ea175355b6c4ebb1ff96b7d6bac9929e10b3e",
                   "3118478fbbc9922e9802d4461b3f8f99ee28f55681fd163e8eeeb77b180710bd")


def pair_for_revision(revision):
    # Historical replays retain their own independently signed reference.
    if revision == "e2554c6004be2c0d0bc54410a5874beb2d85b1e5":
        return Comparison(27, 28, BETA28_CONTROL, BETA28_DIGEST, first_beta28=True)
    return {BETA16.revision: BETA15, BETA17.revision: BETA16, BETA18.revision: BETA17, BETA19.revision: BETA18, BETA20.revision: BETA19, BETA21.revision: BETA20, BETA22.revision: BETA21, BETA23.revision: BETA22, BETA24.revision: BETA23, BETA25.revision: BETA24, BETA26.revision: BETA25, BETA27.revision: BETA26, BETA28.revision: BETA27, BETA29.revision: BETA28, BETA29R2.revision: BETA29, BETA30.revision: BETA29R2, BETA31.revision: BETA30, BETA32.revision: BETA31, TRIAL.revision: BETA32}.get(revision, TRIAL)


# Keep BASE tied to the historical archive above.
CONTROL12 = "35096ac64756263b21c16c4ef226f24cee502905"
