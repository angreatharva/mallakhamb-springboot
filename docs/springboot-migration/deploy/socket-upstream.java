# /etc/caddy/snippets/socket-upstream in Java mode (written by `mallakhamb-backend java`).
# Java's Socket.IO listens on SOCKET_PORT=5001 (netty-socketio), apart from Tomcat on 5000.
reverse_proxy 127.0.0.1:5001
