//go:build !linux

package localmusic

import "os"

func safeAudioFile(info os.FileInfo) bool { return info.Mode().IsRegular() }

func fileVersion(os.FileInfo) string { return "" }

func openFile(parent *os.Root, name string) (*os.File, error) {
	return parent.Open(name)
}

func unlinkFile(parent *os.Root, name string) error {
	return parent.Remove(name)
}

func editInode(os.FileInfo) string { return "" }

func canWriteRecording(dir *os.Root, name string, expected os.FileInfo) bool {
	f, err := dir.OpenFile(name, os.O_WRONLY, 0)
	if err != nil {
		return false
	}
	defer f.Close()
	info, err := f.Stat()
	return err == nil && sameRecording(expected, info)
}
