"""Create a second period on the same 40s timeline, with aligned independent GOPs."""
from pathlib import Path
from xml.etree import ElementTree as ET
from copy import deepcopy
import sys

root = Path(sys.argv[1])
hls = root / "vod.m3u8"
playlist = hls.read_text()
assert playlist.count("vod0.ts\n") == 1
hls.write_text(playlist.replace("vod0.ts\n", "vod0.ts\n#EXT-X-DISCONTINUITY\n"))

manifest = root / "vod.mpd"
tree = ET.parse(manifest)
mpd = tree.getroot()
ns = "urn:mpeg:dash:schema:mpd:2011"
ET.register_namespace("", ns)
first, = mpd.findall(f"{{{ns}}}Period")
second = deepcopy(first)
second.set("id", "1")
second.set("start", "PT4S")
first.set("duration", "PT4S")
for template in second.iter(f"{{{ns}}}SegmentTemplate"):
    template.set("presentationTimeOffset", str(int(template.attrib["timescale"]) * 4))
mpd.append(second)
tree.write(manifest, xml_declaration=True, encoding="utf-8")
