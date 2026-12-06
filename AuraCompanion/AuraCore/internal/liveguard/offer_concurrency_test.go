package liveguard

import (
 "context"
 "net/http"
 "path/filepath"
 "testing"

 "github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/auraconnect"
 "github.com/AwesomeDadNO/AuraSystem/AuraCore/internal/guard"
)
func TestPendingEnrollmentIsStableAndCannotBeOverwritten(t *testing.T) {
 ctx,cancel:=context.WithCancel(context.Background());defer cancel()
 vault,err:=guard.NewVault(make([]byte,32));if err!=nil {t.Fatal(err)}
 dir:=filepath.Join(t.TempDir(),"guard")
 if err=Provision(dir,vault,"127.0.0.1:0");err!=nil {t.Fatal(err)}
 endpoint,err:=StartDeviceHTTP(ctx,"127.0.0.1:0",dir,http.NotFoundHandler(),func(string,string)bool{return true},func(string,string)(auraconnect.Hello,error){return auraconnect.Hello{},nil},vault);if err!=nil {t.Fatal(err)}
 pair,err:=StartPairingHTTPS(ctx,"127.0.0.1:0",dir,endpoint,func(id string)bool{return id=="phone" || id=="tv"});if err!=nil {t.Fatal(err)}
 first,err:=pair.Offer("phone");if err!=nil {t.Fatal(err)}
 retry,err:=pair.Offer("phone");if err!=nil || retry.Offer.Token!=first.Offer.Token {t.Fatal("retry invalidated the in-flight enrollment")}
 if _,err=pair.Offer("tv");err==nil {t.Fatal("another device overwrote the pending enrollment")}
}
