import asyncio
import json
import aiohttp
import os
import aio_pika
import aiohttp_cors
import uuid
import io
import csv
from bson import ObjectId
from aiohttp import web
from pathlib import Path
from motor.motor_asyncio import AsyncIOMotorClient
from datetime import datetime, timezone

# 起動時に今日の日付の取得(yyyy-mm-ddThh:mm:ss の形式)
now = datetime.now()
TODAY_DATE = now.strftime("%Y-%m-%dT%H:%M:%S")

# パラメータ設定
BASE_PATH = Path(__file__).resolve().parent
PARAMETER_FILE = 'parameters.json'
PARAMETER_FILE_PATH = BASE_PATH / PARAMETER_FILE
DEFAULT_PARAMS = {"計算手法": "manual_mode", "計測項目": "RSSI", "voxel_size": 1, "補間開始時刻": TODAY_DATE, "補間周期": 60, 
                  "補間エリアサイズx0": -5, "補間エリアサイズy0": 40, "補間エリアサイズx1": -25, "補間エリアサイズy1": 20, 
                  "length_scale_space": 20, "length_scale_time": 43200, "sigma": 10, "alpha": 1e-10}

# 受信開始停止のログファイル設定
STARTEND_LOG_FILE = 'startendlog.txt'
STARTEND_LOG_FILE_PATH = BASE_PATH / STARTEND_LOG_FILE

# RabbitMQ設定
RABBITMQ_URI = 'amqp://guest:guest@localhost/'
QUEUE_FROM_DATA_RECEPTION = 'result_from_data_reception'         # データ受信部からの専用キュー定義
QUEUE_TO_DATA_RECEPTION = 'task_for_data_reception'              # データ受信部への専用キュー定義
QUEUE_FROM_DATA_INTERPOLATION = 'result_from_data_interpolation' # データ補間部からの専用キュー定義
QUEUE_TO_DATA_INTERPOLATION = 'task_for_data_interpolation'      # データ補間部への専用キュー定義

# MongoDB設定
MONGO_URI = 'mongodb://localhost:27017/'
DB_NAME = 'digital_twin_platform'            # データベース名
MONGO_RAW_DATA = 'raw_data'                  # コレクション名(生データ)
MONGO_VOXEL_DATA = 'voxel_data'              # コレクション名(補間voxelデータ)
MONGO_DESTINATION_DATA = 'destination_data'  # コレクション名(目的地データ)

# MongoDBクライアント
mongo_client = AsyncIOMotorClient(MONGO_URI)
db = mongo_client[DB_NAME]
collection_voxel_data = db[MONGO_VOXEL_DATA]
collection_destination_data = db[MONGO_DESTINATION_DATA]

# 定期実行を制御するフラグ
is_publishing_periodic = False

# アクティブなWebSocket接続を保持するセット
active_websockets = set()

class JSONEncoder(json.JSONEncoder):
    """
    MongoDB固有のデータ型であるObjectIdをJSON形式に
    変換できるようにするためのクラス定義
    """
    def default(self, o):
        if isinstance(o, ObjectId):
            return str(o)
        return json.JSONEncoder.default(self, o)

async def startup_parameter(request):
    """
    ブラウザ起動時のパラメータファイルのパスを戻す
    """
    if not os.path.exists(PARAMETER_FILE_PATH):
        return web.Response(status=404, text="File not found.")
    return web.FileResponse(PARAMETER_FILE_PATH)

async def load_parameters():
    """
    パラメータの読み込み関数
    """
    global SERVER_PARAMETERS
    if os.path.exists(PARAMETER_FILE_PATH):
        try:
            with open(PARAMETER_FILE_PATH, 'r', encoding='utf-8') as f:
                SERVER_PARAMETERS = json.load(f)
                return
        except (json.JSONDecodeError, IOError):
            print(f"Error reading {PARAMETER_FILE_PATH}, using defaults.")
            
    SERVER_PARAMETERS = DEFAULT_PARAMS.copy()

async def set_parameter(request):
    """
    パラメータの設定関数
    """
    global is_publishing_periodic
    global SERVER_PARAMETERS

    # クライアントからのデータ設定
    data = await request.json()
    SERVER_PARAMETERS = data.copy()
    # 設定の保存
    await save_parameters()

    return web.json_response({
        "status": "success", 
        "message": f"Command /set_parameter' sent to dreception. Periodic publishing updated."
    })

async def save_parameters():
    """
    パラメータの書き込み関数
    """
    with open(PARAMETER_FILE_PATH, 'w', encoding='utf-8') as f:
        json.dump(SERVER_PARAMETERS, f, ensure_ascii=False, indent=4)

async def periodic_publisher():
    """
    定期的にパラメータをパブリッシュする関数
    """
    global SERVER_PARAMETERS
    global is_publishing_periodic
    
    connection = None
    try:
        connection = await aio_pika.connect_robust(RABBITMQ_URI)
        channel = await connection.channel()
        
        while True:
            if is_publishing_periodic:
                interval = SERVER_PARAMETERS.get("補間周期", 5)
                
                message_body = {
                    "task": "parameters_set",
                    "interval_seconds": interval,
                    "parameters": SERVER_PARAMETERS
                }
                
                await channel.default_exchange.publish(
                    aio_pika.Message(body=json.dumps(message_body).encode('utf-8')),
                    routing_key=QUEUE_TO_DATA_INTERPOLATION,
                )
                print(f"Published parameters periodically (every {interval}s) to データ補間部.")
            await asyncio.sleep(max(1, SERVER_PARAMETERS.get("補間周期", 5))) 
    except Exception as e:
        print(f"Periodic publisher failed: {e}")
    finally:
        if connection:
            await connection.close()

async def save_stratendlog(status):
    """
    開始日時/停止日時の記録
    """
    nowtime = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    log_entry = f"{status}: {nowtime}\n"
    with open(STARTEND_LOG_FILE_PATH, 'a', encoding='utf-8') as f:
       f.write(log_entry)

pending_responses = {}
async def reception_control(request):
    """
    HTTPハンドラー (データ受信開始/停止指示)
    """
    global is_publishing_periodic
    action = request.match_info.get('action') # URLからアクションを取得 (start, stop)
    
    if action not in ['start', 'stop']:
        return web.json_response({"status": "error", "message": "Invalid action (use start/stop)"}, status=400)

    correlation_id = str(uuid.uuid4())
    loop = asyncio.get_running_loop()
    future = loop.create_future()
    pending_responses[correlation_id] = future
    task_name = f"{action}_reception"
    
    try:
        connection = await aio_pika.connect_robust(RABBITMQ_URI)
        channel = await connection.channel()

        async with connection:
            await channel.default_exchange.publish(
                aio_pika.Message(
                    body=json.dumps({"task": task_name}).encode(),
                    correlation_id=correlation_id
                ),
                routing_key=QUEUE_TO_DATA_RECEPTION,
            )
        print(f"Control message '{task_name}' sent to RabbitMQ (for data_reception).")
        try:
            result_data = await asyncio.wait_for(future, timeout=5.0)
        except asyncio.TimeoutError:
            return web.json_response({"status": "error", "message": "Response timeout"}, status=504)

        if action == 'start': 
            is_publishing_periodic = True
            print("Action 'start' received. Started periodic parameter publishing.")

        elif action == 'stop':
            is_publishing_periodic = False
            print("Action 'stop' received. Stopped periodic parameter publishing.")
        
        await save_stratendlog(action)
        return web.json_response(result_data)
    except Exception as e:
        print(f"Failed to send message to RabbitMQ: {e}")
        return web.json_response({"status": "error", "message": "Failed to send command."}, status=500)
    finally:
        pending_responses.pop(correlation_id, None)

async def start_interpolation(request):
    """
    HTTPハンドラー (データ補間の開始/停止指示)
    """
    global is_publishing_periodic
    is_publishing_periodic = not is_publishing_periodic
    status_msg = "STARTED" if is_publishing_periodic else "STOPPED"
    print(f"Periodic publishing of parameters has been {status_msg} via /start_interpolation endpoint.")
    return web.json_response({
        "status": "success", 
        "message": f"Periodic parameter publishing is now {status_msg}.",
        "publishing_status": is_publishing_periodic
    })

def flatten_dict(d, parent_key='', sep='.'):
    """ネストされた辞書をドット区切りのフラットな辞書に変換する"""
    items = []
    for k, v in d.items():
        new_key = f"{parent_key}{sep}{k}" if parent_key else k
        if isinstance(v, dict):
            items.extend(flatten_dict(v, new_key, sep=sep).items())
        else:
            items.append((new_key, v))
    return dict(items)

def format_timestamp_for_csv(doc_flat):
    """
    フラット化された辞書を受け取り、'timestamp'キーの値を指定されたISO 8601形式に変換する。
    """
    formatted_doc = doc_flat.copy() # dictをコピーして操作する（元のdictを変更しないようにする）
    timestamp_key = 'timestamp'
    if timestamp_key in formatted_doc and isinstance(formatted_doc[timestamp_key], datetime):
        dt_object = formatted_doc[timestamp_key]
        # タイムゾーン情報がない場合はUTCを付与する
        if dt_object.tzinfo is None:
            dt_object = dt_object.replace(tzinfo=timezone.utc)

        # ISO 8601形式（ミリ秒とタイムゾーン含む）にフォーマット
        formatted_doc[timestamp_key] = dt_object.isoformat()
    return formatted_doc

async def download(request):
    """
    HTTPハンドラー (ダウンロード)
    """
    global is_publishing_periodic

    # クライアントからのデータ設定
    data = await request.json()
    category = data['category']
    download_collection = db[category]
    start_dl_time = ''
    end_dl_time = ''

    if data['start_dl_time']:
        start_dl_time = data['start_dl_time']

    if data['end_dl_time']:
        end_dl_time = data['end_dl_time']
    
    # 開始日時/終了日時の範囲指定
    query_filter_dest_data = {}
    scope = {}
    if start_dl_time and end_dl_time:
        scope = {"timestamp": {"$gte": start_dl_time, "$lte": end_dl_time}}
    elif start_dl_time:
        scope = {"timestamp": {"$gte": start_dl_time}}
    elif end_dl_time:
        scope = {"timestamp": {"$lte": end_dl_time}}
    query_filter_dest_data = scope

    # 出力除外項目の指定
    projection_dest_data = {"_id": 0}

    # データの取得
    data_cursor = download_collection.find(query_filter_dest_data, projection_dest_data)
    first_document = await data_cursor.to_list(length=1)
    if not first_document:
        # データが空の場合
        return web.json_response(
            {"status": "info", "message": "該当データがありません"},
            status=404
        )
    # 取得した1件目とヘッダーを取り出す
    first_doc_raw = first_document[0]
    first_doc_flat = flatten_dict(first_doc_raw)
    dynamic_fieldnames = list(first_doc_flat.keys())

    # データある場合
    dl_now = datetime.now()
    sl_date = dl_now.strftime("%Y%m%d_%H%M%S")
    response = aiohttp.web.StreamResponse(
        status=200,
        reason='OK',
        headers={
            'Content-Type': 'text/csv',
            'Content-Disposition': f'attachment; filename="{sl_date}_{category}"'
        }
    )   
    await response.prepare(request)

    try:
        # ヘッダーと最初の1件を書き込む
        si = io.StringIO()
        writer = csv.DictWriter(si, fieldnames=dynamic_fieldnames)
        # ヘッダー書き込み
        writer.writeheader()
        # 1件目のデータ書き込み
        row_to_write_first = format_timestamp_for_csv(first_doc_flat)
        writer.writerow(row_to_write_first)        
        
        await response.write(si.getvalue().encode('utf-8'))
        si.close()        
        
        async for doc in data_cursor:
            # 2件目以降のデータ行を書き込む
            si = io.StringIO()
            writer = csv.DictWriter(si, fieldnames=dynamic_fieldnames)
            flat_doc = flatten_dict(doc)
            row_to_write = format_timestamp_for_csv(flat_doc)
            writer.writerow({k: row_to_write.get(k, '') for k in dynamic_fieldnames}) # フィールドが存在しない場合は空文字
            await response.write(si.getvalue().encode('utf-8'))
            si.close()
    except Exception as e:
        print(f"Error during CSV streaming: {e}")
    finally:
        await response.write_eof()
    return response
 
async def send_display_data_latest_loop(ws):
    """
    停止リクエストまたはデータ終了までGUIの描画データを送り続ける(最新)
    """
    while getattr(ws, 'is_display_start', False):
        # 最新の目的地データを1件取得
        query_filter_dest_data = {}
        projection_dest_data = {"log": 0, "_id": 0} 
        dest_data = await collection_destination_data.find(query_filter_dest_data, projection_dest_data).sort("timestamp", -1).limit(1).to_list(length=1)

        # print(dest_data) #　テスト用(描画データ表示)
        dl_now = datetime.now()
        sl_date = dl_now.strftime("%Y-%m-%dT%H:%M:%S")
        print(f"\n{sl_date} : send_display_data_latest_loop(ws)")

        if dest_data:
            data_time = dest_data[0].get("timestamp")

            # 目的地データのtimestampと一致する補間voxelデータを取得
            query_filter_vox_data = {"timestamp": {"$eq": data_time}}
            projection_vox_data = {"_id": 0} 
            vox_data = await collection_voxel_data.find(query_filter_vox_data, projection_vox_data).sort("_id", 1).to_list(length=None)

            if vox_data:
                # 補間voxelデータと目的地データを結合
                combined_data = {
                    "voxel_data": vox_data,
                    "target_data": dest_data
                }
                try:
                    message_to_send = json.dumps(combined_data, indent=2, ensure_ascii=False)
                    if message_to_send:
                        try:
                            await ws.send_str(message_to_send) # 送信
                        except Exception as e:
                            print(f"Error sending data in loop, stopping loop for this client: {e}")
                            ws.is_display_start = False
                            break
                    # else:
                        # データ無しの場合
                        # await ws.send_str(json.dumps({"status": "info", "message": "Reached end of collection_voxel_data. Stopping auto-fetch."}))
                        # ws.is_display_start = False
                except TypeError as e:
                    print(f"データのシリアライズ中にTypeErrorが発生しました: {e}")
                except Exception as e:
                    print(f"予期しないエラーが発生しました: {e}")
            else:
                # 該当する補間voxelデータがない場合
                print("no voxel_data")
        else:
            # 最新の目的地データがない場合
            print("no target_data")
        # 次のデータ取得までの待ち時間(秒)
        interval = SERVER_PARAMETERS.get("補間周期", 5)
        await asyncio.sleep(interval)

async def send_display_data_past_loop(ws, start_time, end_time):
    """
    停止リクエストまたはデータ終了までGUIの描画データを送り続ける(過去)
    """
    # 指定された過去の目的地データを取得
    query_filter_dest_data = {}
    scope = {}
    if start_time and end_time:
        scope = {"timestamp": {"$gte": start_time, "$lte": end_time}}
    elif start_time:
        scope = {"timestamp": {"$gte": start_time}}
    elif end_time:
        scope = {"timestamp": {"$lte": end_time}}

    query_filter_dest_data = scope
    projection_dest_data = {"log": 0, "_id": 0} 
    dest_data = await collection_destination_data.find(query_filter_dest_data, projection_dest_data).sort("timestamp", 1).to_list(length=None)
    
    if dest_data:
        # 目的地データの件数分ループ
        for data in dest_data:
            data_time = data['timestamp']
            # 目的地データのtimestampと一致する補間voxelデータを取得
            query_filter_vox_data = {"timestamp": {"$eq": data_time}}
            projection_vox_data = {"_id": 0} 
            vox_data = await collection_voxel_data.find(query_filter_vox_data, projection_vox_data).sort("_id", 1).to_list(length=None)

            if vox_data:
                # 補間voxelデータと目的地データを結合
                combined_data = {
                    "voxel_data": vox_data,
                    "target_data": [data]
                }
                try:
                    message_to_send = json.dumps(combined_data, indent=2, ensure_ascii=False)

                    if message_to_send:
                        try:
                            await ws.send_str(message_to_send) # 送信
                        except Exception as e:
                            print(f"Error sending data in loop, stopping loop for this client: {e}")
                            ws.is_display_start = False
                            break
                    # else:
                        # データ無しの場合
                        # await ws.send_str(json.dumps({"status": "info", "message": "Reached end of collection_voxel_data. Stopping auto-fetch."}))
                        # ws.is_display_start = False
                except TypeError as e:
                    print(f"データのシリアライズ中にTypeErrorが発生しました: {e}")
                except Exception as e:
                    print(f"予期しないエラーが発生しました: {e}")
                finally:
                    # 次のデータ取得までの待ち時間(秒)
                    await asyncio.sleep(1)
            else:
                # 該当する補間voxelデータがない場合
                print("no voxel_data")
    else:
        # 最新の目的地データがない場合
        print("no target_data")
    
async def websocket_handler(request):
    """
    WebSocketハンドラー(描画用)
    """
    ws = web.WebSocketResponse()
    await ws.prepare(request)
    active_websockets.add(ws)
    print(f"WebSocket connection established. Total active connections: {len(active_websockets)}")

    # 接続ごとに状態フラグと最後に取得したtimestampを初期化
    ws.is_display_start = False
    ws.last_fetched_timestamp = None
    fetch_loop_task = None # ループタスクを管理する変数

    try:
        # WebSocket接続中はメッセージの受信を待ち続ける (クライアントからのメッセージ処理が必要ならここに追加)
        async for msg in ws:
            if msg.type == aiohttp.WSMsgType.TEXT:
                data = json.loads(msg.data)
                action = data.get('action', '') 
                print(f"Received message from client: {action}")
                # 最新表
                if action == "start_display_latest":
                    if not ws.is_display_start:
                        ws.is_display_start = True
                        # 新しいタスクとしてループを開始
                        fetch_loop_task = asyncio.create_task(send_display_data_latest_loop(ws))
                    else:
                        await ws.send_str(json.dumps({"status": "info", "message": "Auto fetch already running."}))
                # 過去表示
                elif action == "start_display_past":
                    if not ws.is_display_start:
                        ws.is_display_start = True
                        start_time = data.get('start_time', '')
                        end_time = data.get('end_time', '')
                        fetch_loop_task = asyncio.create_task(send_display_data_past_loop(ws, start_time, end_time))
                    else:
                        await ws.send_str(json.dumps({"status": "info", "message": "Auto fetch already running."}))
                # 表示停止
                elif action == "stop_display":
                    if ws.is_display_start:
                        ws.is_display_start = False
                        if fetch_loop_task:
                            fetch_loop_task.cancel() # タスクをキャンセル
                        await ws.send_str(json.dumps({"status": "info", "message": "Auto fetching stopped."}))
                    else:
                        await ws.send_str(json.dumps({"status": "info", "message": "Auto fetch already stopped."}))
            elif msg.type == aiohttp.WSMsgType.ERROR:
                print(f"WebSocket connection closed with error: {ws.exception()}")
    finally:
         # 接続終了時にループタスクがあればキャンセル
        if fetch_loop_task and not fetch_loop_task.done():
            fetch_loop_task.cancel()
        active_websockets.remove(ws)
        print(f"WebSocket connection closed. Total active connections: {len(active_websockets)}")
        await ws.close()
    return ws

connected_queues = set()
async def consume_queue(queue_name):
    """
    複数キューの処理する(RabbitMQ)
    """
    connection = None
    try:
        connection = await aio_pika.connect_robust(RABBITMQ_URI)
        async with connection:
            channel = await connection.channel()
            queue = await channel.declare_queue(queue_name)
            async with queue.iterator() as queue_iter:
                async for message in queue_iter:
                    async with message.process():
                        result = json.loads(message.body)
                        cid = message.correlation_id
                        if cid in pending_responses:
                            f = pending_responses.pop(cid)
                            if not f.done():
                                f.set_result(result)
                        print(f"Received result from [Queue: {queue_name}]: {result}")
    except Exception as e:
        print(f"Consumer for queue '{queue_name}' failed: {e}")
        if connection:
            await connection.close()

async def consume_results():
    """
    RabbitMQコンシューマー
    """
    await asyncio.gather(
        consume_queue(QUEUE_FROM_DATA_RECEPTION),
        consume_queue(QUEUE_FROM_DATA_INTERPOLATION)
    )

# HTTPアプリケーションの設定
http_app = web.Application()
http_app.router.add_get('/startup_parameter', startup_parameter)
http_app.router.add_post('/reception/{action}', reception_control)
http_app.router.add_post('/start_interpolation', start_interpolation)
http_app.router.add_post('/set_parameter', set_parameter)
http_app.router.add_post('/download', download)
# CORS設定(HTTP)
cors = aiohttp_cors.setup(http_app, defaults={
    "*": aiohttp_cors.ResourceOptions(
        allow_credentials=True,
        expose_headers="*",
        allow_headers="*",
        allow_methods="*",
    )
})
for route in list(http_app.router.routes()):
    cors.add(route)

# WebSocketアプリケーションの設定
ws_app = web.Application()
ws_app.router.add_get('/ws', websocket_handler)
# CORS設定(WebSocket)
cors_ws = aiohttp_cors.setup(ws_app, defaults={
    "*": aiohttp_cors.ResourceOptions(
        allow_credentials=True,
        expose_headers="*",
        allow_headers="*",
        allow_methods=["GET"],
    )
})
for route in list(ws_app.router.routes()):
    cors_ws.add(route)

async def main():
    """
    サーバーを起動するメイン関数
    """
    # HTTPサーバーのセットアップ (ポート8766)
    http_runner = web.AppRunner(http_app)
    await http_runner.setup()
    http_site = web.TCPSite(http_runner, '0.0.0.0', 8766)

    # WebSocketサーバーのセットアップ (ポート8765)
    ws_runner = web.AppRunner(ws_app)
    await ws_runner.setup()
    ws_site = web.TCPSite(ws_runner, '0.0.0.0', 8765)

    print("Starting servers...")
    print("HTTP Server starting on http://0.0.0.0:8766")
    print("WebSocket Server starting on ws://0.0.0.0:8765/ws")
    print(f"Connecting to MongoDB at {MONGO_URI} (DB: {DB_NAME}, collection_voxel_data: {MONGO_VOXEL_DATA})")
    print("全体制御部起動中...To exit press CTRL+C")
    
    await http_site.start()
    await ws_site.start()

    await load_parameters()
    if not os.path.exists(PARAMETER_FILE_PATH):
        await save_parameters()
    
    asyncio.create_task(consume_results())
    asyncio.create_task(periodic_publisher())

    while True:
        await asyncio.sleep(86400)

if __name__ == '__main__':
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        print("Server shutdown initiated.")
