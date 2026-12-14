# Security & responsible disclosure

This repository documents offensive-security techniques for **authorized penetration testing and lab environments only**. By using or contributing to this project, you agree to [DISCLAIMER.md](DISCLAIMER.md).

## Intended use

- Red-team exercises with signed rules of engagement
- Physical access / USB-drop simulations in controlled ranges
- Security research on HID attack surfaces and mitigations
- Demonstrations you own or have written permission to test

## Prohibited use

Do not use this project against systems, organizations, or individuals without explicit authorization. Payload examples use placeholders; operators must supply their own lab infrastructure.

## Reporting vulnerabilities

If you find a security issue in this tooling itself (not target systems), open a **private** GitHub security advisory or contact the maintainer through your preferred channel listed in the README.

## Repository hygiene

- Do not commit live C2 URLs, credentials, implants, or client-specific ROE data.
- Keep engagement-specific scripts in a local `operator/` directory (gitignored) or a private repo.