//go:build !windows

package voxbridge

import "golang.org/x/sys/unix"

func freeBytes(path string) (uint64, error) {
	var s unix.Statfs_t
	e := unix.Statfs(path, &s)
	return s.Bavail * uint64(s.Bsize), e
}
