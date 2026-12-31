import asyncio
import hmac
import socket
import ssl
from pathlib import Path

TOKEN = bytes.fromhex(Path("access").read_text().strip())
TARGET = ("127.0.0.1", 39586)
LIMIT = 8192


async def forward(reader, udp):
    loop = asyncio.get_running_loop()
    while True:
        size = int.from_bytes(await reader.readexactly(2), "big")
        if size > LIMIT:
            return
        if size:
            await loop.sock_sendall(udp, await reader.readexactly(size))


async def reverse(udp, writer):
    loop = asyncio.get_running_loop()
    while True:
        packet = await loop.sock_recv(udp, LIMIT + 1)
        if len(packet) > LIMIT:
            continue
        writer.write(len(packet).to_bytes(2, "big") + packet)
        await writer.drain()


async def connection(reader, writer):
    tasks = []
    try:
        auth = await asyncio.wait_for(reader.readexactly(32), timeout=8)
        if not hmac.compare_digest(auth, TOKEN):
            return
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as udp:
            udp.setblocking(False)
            udp.connect(TARGET)
            writer.write(b"OK")
            await writer.drain()
            tasks = [asyncio.create_task(forward(reader, udp)),
                     asyncio.create_task(reverse(udp, writer))]
            await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
    except (OSError, EOFError, asyncio.TimeoutError):
        pass
    finally:
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
        writer.close()


async def main():
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain("cert.pem", "key.pem")
    server = await asyncio.start_server(connection, "0.0.0.0", 39443, ssl=context,
                                        ssl_handshake_timeout=8)
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
