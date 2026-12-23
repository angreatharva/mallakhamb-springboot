# /etc/caddy/snippets/socket-upstream in Java mode (written by `mallakhamb-backend java`).
# Java's Socket.IO listens on SOCKET_PORT=5002 (netty-socketio), apart from Tomcat on 5000.
# Not 5001: the nightly e2e API (mallakhamb-e2e-api.service) already binds 127.0.0.1:5001 (K161).
reverse_proxy 127.0.0.1:5002
