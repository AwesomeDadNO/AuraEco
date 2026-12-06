# Pairing and integration usability

Scope: restore QR visibility, remove manual certificate-key entry, support six-digit-code-only trusted bootstrap, split System/Integrations into independent tabs, repair Windows HTTPS availability and produce Core Windows plus Box Android phone/TV packages.

Security: manual codes authenticate the server through a PAKE using the native AuraGuard helper before any pairing token is exchanged. Keep certificate pinning, expiry and claim limits. QR retains its authenticated pin payload. Never trust an unauthenticated advertised fingerprint.

Implementation: Go SRP code bootstrap shared by Core and packaged helper; explicit bounded challenge sessions with client-first proof, domain-separated authenticated encryption of the HTTPS identity, no code sent over the bootstrap channel. UI presents only QR or six digits. Actual claim remains pinned HTTPS.

HTTPS: expose startup failure and an enable action; if the default HTTPS port is unavailable, bind a free port and advertise it. Do not replace invalid key files or silently disable security.

Integration UI: one integration per tab with lazy construction of its cards, remembered selection and accessible tab state.

Validation: wrong code, tampering, replay, expiry and successful pin bootstrap; HTTPS status/action and QR response tests; browser tab checks; Android/TV packages and Windows installer checks.

Completed: Core 50 Windows installer and portable archive packaged and integrity checked. Local Core 50 installed with HTTPS and saved Tailscale running; native code-pairing helper verified the live server identity without creating a device grant. Browser verified separate integration tabs and generated QR display. Box 103 optimized TV Preview and non-debuggable phone validation Preview built, installed, version checked on both devices. Go tests/vet and pairing/Guard route tests pass. Windows runtime is not tested on Windows. Automatic review rejected embedding a shared TMDB credential, so the Windows binary uses local configuration and has no shared credential embedded.
