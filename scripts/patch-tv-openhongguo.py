#!/usr/bin/env python3
"""Preserve hongguoTV-specific MiniReel empty-response behavior on openhongguo v1.0.7."""
from pathlib import Path
import subprocess
import sys

ROOT = Path(sys.argv[1]).resolve()

def replace_once(path: str, old: str, new: str) -> None:
    file = ROOT / path
    source = file.read_text(encoding="utf-8")
    count = source.count(old)
    if count != 1:
        raise SystemExit(f"{path}: expected exactly one TV patch target, found {count}")
    file.write_text(source.replace(old, new, 1), encoding="utf-8")

def replace_function(path: str, old_name: str, new_source: str) -> None:
    file = ROOT / path
    source = file.read_text(encoding="utf-8")
    marker = f"func {old_name}("
    start = source.find(marker)
    if start < 0:
        raise SystemExit(f"{path}: function {old_name} not found")
    end = source.find("\nfunc ", start + len(marker))
    if end < 0:
        end = len(source)
    file.write_text(source[:start] + new_source.rstrip() + source[end:], encoding="utf-8")

# Empty HTTP 200 remains ambiguous on TV and must not rotate either identity.
# Keep the observed playback business-code 110001 recovery.
replace_once(
    "sdk/mini_reel.go",
    """func shouldRefreshMiniReel(err error) bool {
\tif errors.Is(err, ErrAnonymousLimited) {
\t\treturn true
\t}
\tvar code *CodeError
\treturn errors.As(err, &code) && code.Code == 110001
}""",
    """func shouldRefreshMiniReel(err error) bool {
\tvar code *CodeError
\treturn errors.As(err, &code) && code.Code == 110001
}""",
)

replace_function(
    "sdk/mini_reel_route_test.go",
    "TestMiniReelRefreshesIdentityAndRetriesCurrentRouteAfterEmptyResponse",
    """func TestMiniReelEmptyResponseDoesNotRefreshIdentity(t *testing.T) {
\tf := &miniReelPlaybackFixture{mode: miniReelRouteEmptySingle}
\tclient := newMiniReelRouteClient(t, f, 0)

\t_, err := client.ResolvePlayback(context.Background(), "7100000000000201", sdk.PlaybackOptions{})
\tif err == nil {
\t\tt.Fatal("expected empty playback response to remain an error")
\t}
\tnormalRegs, miniRegs, _, single, _, _, _ := f.snapshot()
\tif normalRegs != 1 || miniRegs != 1 {
\t\tt.Fatalf("empty response rotated an identity: normal/MiniReel registrations = %d/%d, want 1/1", normalRegs, miniRegs)
\t}
\tif single < 1 {
\t\tt.Fatalf("single route calls = %d, want at least 1", single)
\t}
}""",
)

for path in ("sdk/mini_reel.go", "sdk/mini_reel_route_test.go"):
    subprocess.run(["gofmt", "-w", str(ROOT / path)], check=True)

print("Applied hongguoTV v1.0.7 policy: no MiniReel identity refresh on empty HTTP 200; keep playback 110001 refresh.")
