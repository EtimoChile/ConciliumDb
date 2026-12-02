# Security Policy

ConciliumDb reads and writes database data and resolves database credentials, so
security reports are taken seriously.

## Supported versions

Only the latest released version receives security fixes.

## Reporting a vulnerability

Please **do not open a public issue** for a vulnerability. Report it privately
through GitHub: **Security** tab → **Report a vulnerability** on
<https://github.com/EtimoChile/ConciliumDb>. If that is not available to you,
write to **contacto@etimo.cl** with the subject "ConciliumDb security".

Include the ConciliumDb version, a description of the problem, steps to reproduce
and the potential impact. Do not include real credentials, JDBC URLs with
secrets or real personal data.

We aim to acknowledge a report within 5 business days and to agree on a fix and
disclosure timeline with you. Reporters are credited in the release notes unless
they prefer otherwise.

## Scope

In scope: leaking or mishandling secrets (local secrets file, master key,
logs), SQL or command injection through configuration values, unsafe handling
of synchronized data, and weaknesses in the distribution or release process.

Writes to a protected environment without a matching `--confirm` are in scope
too. Out of scope: changes ConciliumDb was configured and confirmed to make
(including on production databases), and
vulnerabilities in JDBC drivers or other third-party libraries (report those
upstream).
