# Tailnet is the only access control

Kontor is a single-user app running at home. The server and web app have no login; the server binds only to the Tailscale interface, so being on the tailnet is the authentication. Adding app-level auth was rejected as cost without benefit for one user — but this means the server must never be exposed on the LAN or the public internet.
