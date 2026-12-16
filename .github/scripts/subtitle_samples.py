"""Independent surface evidence for the fixed 640x360 slate and yellow top-aligned ASS."""
import subprocess

TIMES = (600, 3100, 6500, 18700)

def valid(counts):
    # Control, first display, sustained display after SRT would end, removal.
    return (len(counts)==4 and counts[0]<15 and min(counts[1:3])>=90 and counts[3]<15)


def yellow(path):
    rgb = subprocess.check_output(["ffmpeg","-loglevel","error","-i",str(path),
        "-vf","scale=640:360:force_original_aspect_ratio=decrease,pad=640:360:(ow-iw)/2:(oh-ih)/2",
        "-pix_fmt","rgb24","-f","rawvideo","-"],timeout=15)
    points = [(i//3)%640 for i in range(0,len(rgb),3)
              if rgb[i]>155 and rgb[i+1]>155 and rgb[i+2]<100]
    # Screenshot can be landscape or the movie can be letterboxed in portrait.
    import struct
    w,h = struct.unpack(">II",path.read_bytes()[16:24])
    height = min(360,640*h/w,360*w/h*9/16)
    top = (360-height)/2
    return sum(1 for i in range(0,len(rgb),3)
               if top <= i//1920 < top+height*.34 and rgb[i]>155 and rgb[i+1]>155 and rgb[i+2]<100), len(points)


def evaluate(folder):
    counts = {}
    for mode in ("None","Off","Srt","Ass"):
        counts[mode] = [yellow(folder/f"mpv{mode}-{t}.png") for t in TIMES]
    (folder/"subtitle-samples.txt").write_text(str(counts))
    observed = counts["Ass"]
    clean = all(total < 15 for mode in ("None","Off","Srt") for _,total in counts[mode])
    good = clean and valid([v for v,_ in observed]) and all(total-v<15 for v,total in observed)
    (folder/"subtitle-results.txt").write_text("PASS ASS visible and removed" if good else "FAIL ASS surface")
    return good


if __name__ == "__main__":
    assert valid([0,190,195,0])
    for case in ([0,0,0,0],[0,140,0,0],[0,140,140,140],[0,0,140,0],[140,140,140,0]):
        assert not valid(case)
    print("Five negative controls for ASS timing and visibility detected")
