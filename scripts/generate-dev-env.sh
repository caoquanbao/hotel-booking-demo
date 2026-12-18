#!/usr/bin/env bash
# Creates .env for the local compose stack from .env.example, replacing every change-me placeholder with a random
# value. Refuses to overwrite an existing .env. Local demo use only.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ -e .env ]] && { echo ".env already exists, not overwriting" >&2; exit 1; }
command -v openssl >/dev/null || { echo "openssl is required" >&2; exit 1; }
while IFS= read -r line; do
  if [[ $line =~ ^([A-Z0-9_]+)=change-me ]]; then
    key=${BASH_REMATCH[1]}
    case $key in
      KYC_ENCRYPTION_KEY) value=$(openssl rand -base64 32) ;;
      OTP_SECRET) value=$(openssl rand -hex 32) ;;
      *) value=$(openssl rand -hex 18) ;;
    esac
    printf '%s=%s\n' "$key" "$value"
  else
    printf '%s\n' "$line"
  fi
done < .env.example > .env
chmod 600 .env
echo ".env created with random local secrets"
