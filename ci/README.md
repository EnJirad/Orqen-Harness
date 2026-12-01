# CI signing key

`debug.keystore` is a **debug-only** signing key shared by every build.

Why it exists: GitHub Actions generates a fresh debug keystore for each runner, so every APK had a
different signature and could not be installed over the previous build ("App not installed").

- Alias: `orqen-debug`
- Store/key password: `orqen-debug` (public on purpose — this is not a secret)
- Validity: 30 years
- Debug builds only; it can never be used to publish a release.

Override without touching the file:

```
MH_CI_DEBUG_STORE_PASSWORD / MH_CI_DEBUG_KEY_ALIAS / MH_CI_DEBUG_KEY_PASSWORD
```

If you want CI APKs to keep the exact signature of your existing local installs, replace
`debug.keystore` with your own keystore and set the three environment variables accordingly.
