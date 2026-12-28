// Decrypts CipherForward output with ProtonMail's OpenPGP library, which shares no code with Bouncy Castle.
package main

import (
	"bytes"
	"fmt"
	"io"
	"os"

	"github.com/ProtonMail/go-crypto/openpgp/armor"
	openpgp "github.com/ProtonMail/go-crypto/openpgp/v2"
)

func decrypt(keyFile, msgFile, plainFile string) error {
	kf, err := os.Open(keyFile)
	if err != nil {
		return err
	}
	defer kf.Close()
	keys, err := openpgp.ReadArmoredKeyRing(kf)
	if err != nil {
		return fmt.Errorf("key: %w", err)
	}
	mf, err := os.Open(msgFile)
	if err != nil {
		return err
	}
	defer mf.Close()
	block, err := armor.Decode(mf)
	if err != nil {
		return err
	}
	md, err := openpgp.ReadMessage(block.Body, keys, nil, nil)
	if err != nil {
		return fmt.Errorf("message: %w", err)
	}
	got, err := io.ReadAll(md.UnverifiedBody)
	if err != nil {
		return err
	}
	want, err := os.ReadFile(plainFile)
	if err != nil {
		return err
	}
	if !bytes.Equal(got, want) {
		return fmt.Errorf("content differs")
	}
	return nil
}

func main() {
	failed := false
	for i := 2; i+1 < len(os.Args); i += 2 {
		if err := decrypt(os.Args[i], os.Args[i+1], os.Args[1]); err != nil {
			failed = true
			fmt.Println("FAIL", os.Args[i], err)
		} else {
			fmt.Println("ok  ", os.Args[i])
		}
	}
	if failed {
		os.Exit(1)
	}
}
