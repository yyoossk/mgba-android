# mGBA for Android の中継サーバー（通信プレイ用）
#   docker build -t mgba-relay -f tools/relay/Dockerfile tools
#   docker run -d --restart unless-stopped -p 7777:7777/tcp -p 7777:7777/udp mgba-relay
FROM python:3.12-alpine
WORKDIR /app
COPY relay_server.py /app/relay_server.py
ENV PYTHONUNBUFFERED=1
EXPOSE 7777/tcp 7777/udp
ENTRYPOINT ["python3", "/app/relay_server.py"]
CMD ["7777"]
