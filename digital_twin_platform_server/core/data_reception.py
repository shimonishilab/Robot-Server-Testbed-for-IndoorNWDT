import asyncio
import json
import aio_pika
# import datetime
import socket
from motor.motor_asyncio import AsyncIOMotorClient

# RabbitMQの設定
RABBITMQ_URI = 'amqp://guest:guest@localhost/'
QUEUE_FROM_OVERALL_CONTROL = 'task_for_data_reception'   # 全体制御部からの専用キュー定義
QUEUE_TO_OVERALL_CONTROL = 'result_from_data_reception'  # 全体制御部への専用キュー定義

# MongoDBの設定
MONGO_URI = 'mongodb://localhost:27017/'
DB_NAME = 'digital_twin_platform' # データベース名
MONGO_RAW_DATA = 'raw_data'         # コレクション名(生データ)

# TCPサーバーの設定
SERVER_IP = "0.0.0.0"
SERVER_PORT = 65432
LISTEN_NUM = 5
BUFFER_SIZE = 1024

# 処理状態を保持するグローバル変数とMongoDB、TCPサーバーオブジェクト
is_running = False         
mongo_client = None
db_collection = None 
tcp_server_instance = None
connected_clients = set()

async def send_status_to_overall_control(correlation_id, channel, status_message):
    """
    全体制御部(overall_control.py)へ現在の状態を送信する
    """
    try:
        await channel.default_exchange.publish(
            aio_pika.Message(
                body=json.dumps(status_message).encode(),
                correlation_id = correlation_id
            ),
            routing_key=QUEUE_TO_OVERALL_CONTROL,
        )
        print(f"Sending the results [Queue: {QUEUE_TO_OVERALL_CONTROL}]: {status_message}")
    except Exception as e:
        print(f"Failed to send status to RabbitMQ: {e}")

async def handle_client(reader, writer, channel):
    """
    クライアントからのTCPデータを受信し、MongoDBへ格納する
    """
    addr = writer.get_extra_info('peername')
    print(f"Connection established with {addr}")
    connected_clients.add(writer)

    try:
        while True:
            # 1行読み込み（タイムアウト5分）
            try:
                line_bytes = await asyncio.wait_for(reader.readline(), timeout=300.0)
            except asyncio.TimeoutError:
                
                print(f"Timeout: Closing connection with {addr}")
                break
            # EOF検知
            if not line_bytes:
                print("NO DATA")
                break
            # バイナリデータ（バイト列）を文字列に変換し、前後の不要な空白や改行を取り除く
            line = line_bytes.decode('utf-8').strip()
            # 空行はスキップ
            if not line:
                continue
            print(f"\nProcessing line from {addr}: {line!r}")
             
            if db_collection is not None:
                try:
                    # JSON文字列をPythonのオブジェクト(辞書型)に変換
                    document = json.loads(line)
                    # MongoDBへ生データを格納
                    result = await db_collection.insert_one(document)
                except json.JSONDecodeError:
                    print(f"[*] Invalid JSON received (decode error): {line!r}")
                except Exception as e:
                    print(f"[*] Error during MongoDB insertion: {e}")
            else:
                print("MongoDB collection not available.")
    except Exception as e:
        print(f"Error handling client {addr}: {e}")
    finally:
        if writer in connected_clients:
            connected_clients.remove(writer)
        writer.close()
        try:
            await writer.wait_closed()
        except Exception:
            pass
        print(f"Closing connection with {addr}")

async def start_tcp_server(channel):
    """
    TCPサーバーを起動し、クライアントからの接続を待機する
    """
    global tcp_server_instance

    if tcp_server_instance is None:
        tcp_server_instance = await asyncio.start_server(
            lambda r, w: handle_client(r, w, channel),
            SERVER_IP,
            SERVER_PORT,
            backlog=LISTEN_NUM
        )
        addrs = ', '.join(str(sock.getsockname()) for sock in tcp_server_instance.sockets)
        print(f"Serving on {addrs}")

        async with tcp_server_instance:
            await tcp_server_instance.serve_forever()
    else:
        print("TCP server is already running.")

async def stop_tcp_server():
    """
    TCPサーバーを停止する
    """
    global tcp_server_instance
    if tcp_server_instance:
        print("Stopping TCP server...")

        for writer in list(connected_clients):
            sock = writer.get_extra_info('socket')
            if sock:
                import struct
                l_onoff = 1
                l_linger = 0
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack('ii', l_onoff, l_linger))
            writer.close()

        tcp_server_instance.close()
        await tcp_server_instance.wait_closed()
        tcp_server_instance = None
        print("TCP server stopped.")
    else:
        print("TCP server is not running.")


async def consume_tasks():
    """
    全体制御部(overall_control.py)からのタスク/制御メッセージを受信し、状態を制御する
    """
    global is_running, mongo_client, db_collection
    connection = None
    try:
        # MongoDBクライアントの初期化
        mongo_client = AsyncIOMotorClient(MONGO_URI)
        # 指定されたデータベース名とコレクション名を設定
        db_collection = mongo_client[DB_NAME][MONGO_RAW_DATA]
        print(f"Connected to MongoDB: Database='{DB_NAME}', Collection='{MONGO_RAW_DATA}'")
        # RabbitMQ接続の初期化 (ステータス送信のため)
        connection = await aio_pika.connect_robust(RABBITMQ_URI)
        async with connection:
            channel = await connection.channel()
            task_queue = await channel.declare_queue(QUEUE_FROM_OVERALL_CONTROL)
            
            print("Starting services...")
            print("データ受信部起動中...To exit press CTRL+C")

            async with task_queue.iterator() as queue_iter:
                async for message in queue_iter:
                    async with message.process():
                        control_data = json.loads(message.body)
                        action = control_data.get("task")
                        correlation_id = message.correlation_id
                        print(f"\nReceived result from [Queue: {QUEUE_FROM_OVERALL_CONTROL}]: {action}")
                        if action == "start_reception":
                            if not is_running:
                                is_running = True
                                print("Received START command. TCP reception active.")
                                # TCPサーバーを開始
                                asyncio.create_task(start_tcp_server(channel))
                                # 全体制御部へ受信処理開始の送信
                                await send_status_to_overall_control(correlation_id, channel, {"source": "Reception", "status": "Success", "action": "STARTED"})
                            else:
                                print("Already running.")
                        elif action == "stop_reception":
                            if is_running:
                                is_running = False
                                print("Received STOP command. Stopping processing.")
                                # TCPサーバーを停止
                                await stop_tcp_server()
                                # 全体制御部へ受信処理停止の送信
                                await send_status_to_overall_control(correlation_id, channel, {"source": "Reception", "status": "Success", "action": "STOPPED"})
                            else:
                                print("Already stopped.")
                        else:
                            print(f"Received unknown action: {action}")
    except Exception as e:
        print(f"A critical error occurred in consume_tasks: {e}")
    finally:
        # クローズ処理
        await stop_tcp_server()
        if connection:
            await connection.close()
        if mongo_client:
            mongo_client.close()
            print("MongoDB connection closed.")

if __name__ == '__main__':
    try:
        asyncio.run(consume_tasks())
    except KeyboardInterrupt:
        print("Program shutdown initiated by user.")
