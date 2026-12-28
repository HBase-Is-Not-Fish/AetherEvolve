# Flat Pricing Sample (`PricingPolicy`)

This is the minimal reference plugin for the 0.0.5.0 `PricingPolicy` slot. It reads two flat rates (per one million tokens) from its enable-time config and returns a quote only in the host's currency. It does not contain a hard-coded model or source list, and it is not a tiered, discount, or time-of-day billing engine.

## Build

Build the core first so the plugin API jar exists:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts\build.ps1 -Offline
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\pricing-sample\build.ps1
```

Linux/macOS:

```sh
sh scripts/build.sh
sh examples/plugins/pricing-sample/build.sh
```

The package is written to `examples/plugins/pricing-sample/build/org.example.pricing-sample/1.0.0/`. Copy that directory into `<workRoot>/plugins/org.example.pricing-sample/1.0.0/`, then call `POST /api/v1/plugins/refresh`.

## Enable, inspect, disable

```powershell
$base = 'http://127.0.0.1:8080'
$login = Invoke-RestMethod "$base/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body '{"username":"AetherEvolve","password":"123456"}'
$auth = @{ Authorization = "Bearer $($login.accessToken)" }

Invoke-RestMethod "$base/api/v1/plugins/org.example.pricing-sample/versions/1.0.0/enable" -Method Post -Headers $auth -ContentType 'application/json' -Body '{"config":{"mode":"normal","promptPerMillion":0.5,"completionPerMillion":1.5}}'
Invoke-RestMethod "$base/api/v1/pricing" -Headers $auth
Invoke-RestMethod "$base/api/v1/plugins/org.example.pricing-sample/disable" -Method Post -Headers $auth
```

`GET /api/v1/pricing` reports the active source as
`plugin:org.example.pricing-sample@1.0.0:flat-pricing`.

Only one `PricingPolicy` can be active at a time. Enabling another one is rejected with `PRICING_POLICY_OCCUPIED`, and the current policy remains active. Disabling this plugin restores the built-in configurable price table.

## Failure fallback

Enable with `"mode":"throw"` to make the sample throw while quoting. The host records the call with `pricing.fallback=true`, a note describing the plugin fallback, and uses the built-in price table for the estimate. A plugin timeout or a quote in the wrong currency is handled the same way. Pricing plugin failures never fail the model call itself.

The built-in table is edited with `PUT /api/v1/pricing`; its rules are evaluated in order and support `*` in `providerId` and `modelPattern`. A price snapshot is stored with each ledger row, so changing rates later does not rewrite historical estimates.
