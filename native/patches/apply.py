"""Apply small, exact, idempotent changes to tailscale.com v1.106.7.

The dependency is downloaded and authenticated by Go's module checksum database.
Patched source stays generated; patch inputs and tests are source controlled.
"""
from pathlib import Path
import shutil

here = Path(__file__).resolve().parent
root = here.parent / "upstream" / "tailscale"

def change(path, old, new):
    target = root / path
    data = target.read_text(encoding="utf-8")
    if new in data:
        return
    if data.count(old) != 1:
        raise RuntimeError(f"Pinned patch context changed: {path}")
    target.write_text(data.replace(old, new), encoding="utf-8", newline="\n")

change("feature/taildrop/fileops_fs.go", "//go:build !android\n", "// Vox: use upstream filesystem operations for the private Android spool.\n")
change("feature/taildrop/fileops_fs.go", '\tif offset != 0 {', '\t// Vox: a fresh upload must not retain bytes from a longer abandoned partial.\n\tif offset == 0 {\n\t\tif err := fi.Truncate(0); err != nil { fi.Close(); return nil, "", err }\n\t}\n\tif offset != 0 {')
change("feature/taildrop/ext.go", 'localapi.Register("file-targets", serveFileTargets)', 'localapi.Register("file-targets", serveFileTargets)\n\tlocalapi.Register("vox-taildrop-receive", serveVoxReceiveControl)')
change("feature/taildrop/ext.go", 'func (e *Extension) Shutdown() error {', 'func (e *Extension) Shutdown() error {\n\tvoxShutdown(e)')
change("feature/taildrop/peerapi.go", '\tbaseName, err := url.PathUnescape(prefix)', '''\t// Vox gate covers resume/hash requests as well as uploads, without blocking outbound LocalAPI.
\tlease, err := voxBegin(ext, string(h.Peer().StableID()), w, r)
\tif err != nil {
\t\thttp.Error(w, "file receiving unavailable", http.StatusForbidden)
\t\treturn
\t}
\tdefer lease.Close()
\tr = r.WithContext(lease.ctx)
\tbaseName, err := url.PathUnescape(prefix)''')
change("feature/taildrop/peerapi.go", 'taildropMgr.PutFile(clientID(fmt.Sprint(id)), baseName, r.Body, offset, r.ContentLength)', 'taildropMgr.PutFile(clientID(fmt.Sprint(id)), baseName, lease.Reader(r.Body, baseName, r.ContentLength, offset), offset, r.ContentLength)')
change("feature/taildrop/send.go", '\tfinalPath, err := m.opts.fileOps.Rename(partialPath, baseName)', '''\tvar finalPath string
\trename := func() (string, error) { return m.opts.fileOps.Rename(partialPath, baseName) }
\tif v, ok := r.(interface { VoxFinalize(func() (string, error), int64) (string, error) }); ok {
\t\tfinalPath, err = v.VoxFinalize(rename, fileLength)
\t} else {
\t\tfinalPath, err = rename()
\t}''')
for name in ("vox_receive.go", "vox_receive_test.go"):
    shutil.copyfile(here / (name + ".in"), root / "feature" / "taildrop" / name)
print("Applied pinned Taildrop Android spool and independent receive-control adapter")
