#!/usr/bin/env python3
"""mGBA for Android 用の中継サーバー（インターネット越しに通信ケーブルでつなぐ）

使い方:
    python3 relay_server.py [ポート番号]   （省略時 7777）

アプリの「Wi-Fi で通信 → 中継サーバー」で、このサーバーのアドレスと部屋番号を入れる。
同じ部屋番号を入れた人どうしがつながる（部屋を作る人 1 人＋入る人 3 人まで）。
ルーターでこのポート（TCP と UDP）を開けておくこと。

穴あけ（UDP）：アプリの「穴あけ（中継サーバーで相手を探して直接つなぐ）」では、
このサーバーは UDP で住所（外から見た IP とポート）を交換するだけで、ゲームのデータは通らない。

メッセージは 12 バイト固定:
    [種類][番号][送り主][宛先][値 4 バイト][通し番号 2 バイト][予備 2 バイト]
最初に送る 'H'（あいさつ）：宛先 = 0（部屋を作る）／1（入る）、値 = 部屋番号
"""
import asyncio
import struct
import sys

MSG = 12
MAX_PLAYERS = 4


class Room:
    def __init__(self):
        self.players = {}  # ID -> StreamWriter


rooms = {}


def pack(t, seq, frm, to, value=0, mid=0):
    return struct.pack("<BBBBIHH", t, seq, frm, to, value & 0xFFFFFFFF, mid, 0)


async def handle(reader, writer):
    peer = writer.get_extra_info("peername")
    sock = writer.get_extra_info("socket")
    if sock is not None:
        import socket
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    room = None
    my_id = None
    room_no = None
    try:
        hello = await reader.readexactly(MSG)
        if hello[0] != ord("H"):
            return
        role = hello[3]
        room_no = struct.unpack_from("<I", hello, 4)[0]
        room = rooms.setdefault(room_no, Room())
        if role == 0:
            if 0 in room.players:
                print(f"{peer}: 部屋 {room_no} はもう作られています")
                return
            my_id = 0
        else:
            free = [i for i in range(1, MAX_PLAYERS) if i not in room.players]
            if not free:
                print(f"{peer}: 部屋 {room_no} はいっぱいです")
                return
            my_id = free[0]
        room.players[my_id] = writer
        print(f"{peer}: 部屋 {room_no} に {my_id + 1}P として入りました")
        if my_id != 0:
            writer.write(pack(ord("I"), 0, 0, my_id))
            host = room.players.get(0)
            if host:
                host.write(pack(ord("J"), 0, my_id, 0))
        else:
            # 先に入っていた人を知らせる
            for pid, w in room.players.items():
                if pid != 0:
                    writer.write(pack(ord("J"), 0, pid, 0))
                    w.write(pack(ord("I"), 0, 0, pid))
        await writer.drain()
        while True:
            data = bytearray(await reader.readexactly(MSG))
            data[2] = my_id  # 送り主はサーバーが決める
            to = data[3]
            target = room.players.get(to)
            if target is not None and to != my_id:
                target.write(bytes(data))
    except (asyncio.IncompleteReadError, ConnectionError):
        pass
    finally:
        if room is not None and my_id is not None and room.players.get(my_id) is writer:
            del room.players[my_id]
            print(f"{peer}: 部屋 {room_no} から {my_id + 1}P が抜けました")
            if my_id == 0:
                for w in list(room.players.values()):
                    w.close()
                room.players.clear()
            else:
                host = room.players.get(0)
                if host:
                    host.write(pack(ord("L"), 0, my_id, 0))
            if not room.players:
                rooms.pop(room_no, None)
        writer.close()


class PunchRoom:
    def __init__(self):
        self.host = None     # (ip, port)
        self.joiners = {}    # ID -> (ip, port)


punch_rooms = {}


def endpoint_msg(frm, to, addr):
    ip = struct.unpack("!I", __import__("socket").inet_aton(addr[0]))[0]
    return pack(ord("E"), 0, frm, to, ip, addr[1])


class Rendezvous(asyncio.DatagramProtocol):
    """穴あけ用：同じ部屋の人どうしに、お互いの住所を教える"""

    def connection_made(self, transport):
        self.t = transport

    def datagram_received(self, data, addr):
        if len(data) != MSG or data[0] != ord("H"):
            return
        role = data[3]
        room_no = struct.unpack_from("<I", data, 4)[0]
        room = punch_rooms.setdefault(room_no, PunchRoom())
        if role == 0:
            if room.host != addr:
                print(f"穴あけ：部屋 {room_no} のホスト {addr}")
            room.host = addr
            for pid, a in room.joiners.items():
                self.t.sendto(endpoint_msg(pid, 0, a), room.host)
                self.t.sendto(endpoint_msg(0, pid, room.host), a)
        else:
            pid = next((i for i, a in room.joiners.items() if a == addr), None)
            if pid is None:
                free = [i for i in range(1, MAX_PLAYERS) if i not in room.joiners]
                if not free:
                    # いっぱい：いちばん古い人を入れ替える（抜けた人の住所が残っていることがあるため）
                    free = [min(room.joiners)]
                pid = free[0]
                room.joiners[pid] = addr
                print(f"穴あけ：部屋 {room_no} に {pid + 1}P {addr}")
            if room.host:
                self.t.sendto(endpoint_msg(pid, 0, addr), room.host)
                self.t.sendto(endpoint_msg(0, pid, room.host), addr)


async def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 7777
    server = await asyncio.start_server(handle, "0.0.0.0", port)
    loop = asyncio.get_running_loop()
    await loop.create_datagram_endpoint(Rendezvous, local_addr=("0.0.0.0", port))
    print(f"中継サーバーを起動しました（ポート {port}、TCP：中継／UDP：穴あけの住所交換）")
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
