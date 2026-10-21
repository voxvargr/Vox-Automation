//go:build !android

package voxbridge

func setAndroidRoute(string, string)      {}
func preparePlatformStorage(string) error { return nil }
