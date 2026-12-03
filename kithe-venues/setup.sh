#!/usr/bin/env bash
# One-time launch of the Kithe venue-code server on the founder's Cloudflare account (free plan).
# Before: `npx wrangler login` (opens the browser; the founder signs in). No key is ever shown on screen.
set -euo pipefail
cd "$(dirname "$0")"
W="npx --yes wrangler@3"
if grep -q 'TO_BE_CREATED' wrangler.toml; then
  id=$($W kv namespace create VENUES 2>&1 | grep -o 'id = "[0-9a-f]*"' | head -1 | cut -d'"' -f2)
  [ -n "$id" ] || { echo "Could not make the bars' list (KV)."; exit 1; }
  sed -i "s/TO_BE_CREATED/$id/" wrangler.toml; echo "Bars' list made."
fi
# the secret that makes the codes: random, straight into Cloudflare, never printed
head -c 32 /dev/urandom | base64 | tr -d '\n' | $W secret put KITHE_KEY >/dev/null && echo "Code key set (not shown)."
$W deploy 2>&1 | grep -E 'https://|Uploaded|Deployed' || true
echo "Last step, by the founder: $W secret put ADMIN_PASS   (type a password for the bars page; it is not shown)"
