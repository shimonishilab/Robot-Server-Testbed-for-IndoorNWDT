import asyncio
import json
import aio_pika
from motor.motor_asyncio import AsyncIOMotorClient
from bson import ObjectId
import datetime
from datetime import datetime, timezone
from pymongo.errors import BulkWriteError

from sklearn.gaussian_process import GaussianProcessRegressor
import Create_Kernel
import numpy as np
import pandas as pd

# RabbitMQの設定
RABBITMQ_URI = 'amqp://guest:guest@localhost/'
QUEUE_FROM_OVERALL_CONTROL = 'task_for_data_interpolation'   # 全体制御部からの専用キュー定義
QUEUE_TO_OVERALL_CONTROL = 'result_from_data_interpolation'  # 全体制御部への専用キュー定義

# MongoDBの設定
MONGO_URI = 'mongodb://localhost:27017/'
MONGO_DB_NAME = 'digital_twin_platform'
MONGO_RAW_DATA = 'raw_data'                  # コレクション名(生データ)
MONGO_VOXEL_DATA = 'voxel_data'              # コレクション名(補間voxelデータ)
MONGO_DESTINATION_DATA = 'destination_data'  # コレクション名(目的地データ)

class JSONEncoderWithObjectId(json.JSONEncoder):
    """
    MongoDB固有のデータ型であるObjectIdをJSON形式に
    変換できるようにするためのクラス定義
    """
    def default(self, o):
        if isinstance(o, ObjectId):
            return str(o)
        return json.JSONEncoder.default(self, o)

async def auto_mode_processing():
    """
    自動モード処理：

    Args:

    Returns:

    """

    print('auto_mode')

async def manual_mode_processing(raw_data,voxel_data,destination_data,parameter_data):
    """
    手動モード処理：

    Args:

    Returns:

    """

    print('manual_mode')    
    interpolation_start_time = parameter_data.get("parameters").get("補間開始時刻")
    #timestamp_dest_wk = timestamp_voxel_wk = "0000-00-00T00:00:00"
    timestamp_dest_wk = timestamp_voxel_wk = interpolation_start_time

    # 生データ取得(GPRのインプットデータ)
    # 最新10件の生データを取得
    # cursor = raw_data.find().sort('_id', -1).limit(10) 
    # latest_raw_data_list = await cursor.to_list(length=10)

    # 指定された補間開始時刻以降のデータを取得
    query = {"timestamp": {"$gte": interpolation_start_time}}
    cursor = raw_data.find(query).sort('timestamp', 1)
    latest_raw_data_list = await cursor.to_list(length=None)

    # ObjectIdを文字列に変換
    # Prevent An error occurred: Object of type ObjectId is not JSON serializable
    for data in latest_raw_data_list:
        if '_id' in data:
            data['_id'] = str(data['_id'])

    # latest_raw_data = await raw_data.find_one(sort=[('_id', -1)])
    # if latest_raw_data:
    #     latest_raw_data['_id'] = str(latest_raw_data['_id'])

    # 後方互換性のため、最新の1件も保持
    first_interpolation_raw_data = latest_raw_data_list[0] if latest_raw_data_list else None
    latest_raw_data = latest_raw_data_list[-1] if latest_raw_data_list else None
    print(f"len data={len(latest_raw_data_list)}")
    # GPR実行
    result_voxel_data = None
    result_destination_data = None

    # パラメータと生データの有無の確認
#↓ ※※※※※ ----------------------------------------------------------------------------------------------------------
    # MongoDB内の生データが2件未満の場合、GPRを実行できないため修正
    # if parameter_data and latest_raw_data:
    if parameter_data and len(latest_raw_data_list)>=2:
#↑ ※※※※※ ----------------------------------------------------------------------------------------------------------
        dl_now = datetime.now()
        sl_date = dl_now.strftime("%Y-%m-%dT%H:%M:%S")
        #raw_data_count = await raw_data.count_documents({})
        print(f"\n{sl_date} : ")                            
        print(f"Parameter_Data: {parameter_data.get('parameters')}")
        #print(f"Parameter_Data: ")
        #print(json.dumps(parameter_data, indent=2, ensure_ascii=False))
        #print(f"latest_raw_data_list: ")
        #print(json.dumps(latest_raw_data_list, indent=2, ensure_ascii=False))

        result_voxel_data, result_destination_data = await gpr_interpolation(latest_raw_data_list, latest_raw_data['position'],latest_raw_data['timestamp'],parameter_data)


#↓ ※※※※※ ----------------------------------------------------------------------------------------------------------        # 同一日時のvoxelデータが作成されないようにするため、一時修正
        # 補間voxelデータが有る場合、MongoDBへ格納
        # if result_voxel_data is not None:
        if result_voxel_data is not None and timestamp_dest_wk != result_voxel_data[0].get("timestamp"):
            timestamp_dest_wk = result_voxel_data[0].get("timestamp") # 日時を一時保存（同一日時の比較用）
            try:
                result = await voxel_data.insert_many(result_voxel_data)
                print(f"[MongoDB] Inserted {len(result.inserted_ids)} voxel data records.")
            except BulkWriteError as bwe:
                print(bwe.details['writeErrors'])



        #------------------------------------------------------------------------------------
        # Robot制御部(robot_control)へ(path planningの実行)
        #    引数：補間voxelデータ
        #    戻り値：目的地データ
        #result_destination_data = await robot_control(result_voxel_data, last_robot_position, last_timestamp)
        #    result_destination_data = await robot_control(result_voxel_data, latest_raw_data['position'],latest_raw_data['timestamp'])
        #------------------------------------------------------------------------------------



        # 同一日時の目的地データが作成されないようにするため、一時修正
        # 目的地データが有る場合、MongoDBへ格納
        # if result_destination_data is not None:
        if result_destination_data is not None and timestamp_voxel_wk != result_destination_data[0].get("timestamp"): 
            timestamp_voxel_wk = result_destination_data[0].get("timestamp") # 日時を一時保存（同一日時の比較用）
            try:
                result = await destination_data.insert_many(result_destination_data)
                print(f"[MongoDB] Inserted {len(result.inserted_ids)} destination data records.")
            except BulkWriteError as bwe:
                print(bwe.details['writeErrors'])



async def gpr_interpolation(latest_raw_data_list, last_robot_position, last_timestamp,parameter_data):
    """
    GPR補間処理：
        最新の生データリストからGaussian Process Regressionを実行し、
        補間されたvoxelデータを返す。

    Args:
        latest_raw_data_list: 最新10件の生データリスト
        last_robot_position: 最新のロボット位置
        last_timestamp: 最新のタイムスタンプ

    Returns:
        all_predictions: 補間されたvoxelデータのリスト
    """
    try:
        # データが2件未満の場合はGPRを実行できない
        if not latest_raw_data_list or len(latest_raw_data_list) < 2:
            print("[GPR] Not enough data for GPR (need at least 2 points)")
            return None

        # --- 1. 生データをDataFrameに変換 ---
        df_data = []
        for data in latest_raw_data_list:
            # timestampをdatetime型に変換
            # if isinstance(data['timestamp'], str):
            #     dt = datetime.fromisoformat(data['timestamp'])
            # elif isinstance(data['timestamp'], datetime):
            #     dt = data['timestamp']
            # else:
            #     dt = datetime.fromtimestamp(data['timestamp'])
            df_data.append({
                'x': data['position']['x'],
                'y': data['position']['y'],
                'wifi_rssi': data['signal_metrics']['rsrp'],
                'datetime': data['timestamp']
            })

        df = pd.DataFrame(df_data)

        # --- 2. 予測グリッドの定義 ---
        x0 = int(parameter_data.get("parameters").get("補間エリアサイズx0"))  
        y0 = int(parameter_data.get("parameters").get("補間エリアサイズy0"))  
        x1 = int(parameter_data.get("parameters").get("補間エリアサイズx1"))  
        y1 = int(parameter_data.get("parameters").get("補間エリアサイズy1"))  

        x_pred_range = np.linspace(x0, x1, x1-x0+1)
        y_pred_range = np.linspace(y0, y1, y1-y0+1)
        X_pred_grid, Y_pred_grid = np.meshgrid(x_pred_range, y_pred_range)

        # --- 3. トレーニングデータの準備 ---
        x_coords = df['x'].to_numpy()
        y_coords = df['y'].to_numpy()
        #t_coords_numeric = df['datetime'].apply(lambda dt: dt.timestamp()).to_numpy()

        t_coords_numeric = (
            df['datetime']
            .apply(lambda s: datetime.fromisoformat(s).timestamp())
            .to_numpy()
        )

        X_train = np.stack((x_coords, y_coords, t_coords_numeric), axis=1)
        y_train = df['wifi_rssi'].to_numpy()

        # ターゲット変数の中心化
        avg_y = np.mean(y_train)
        y_train_centered = y_train - avg_y

        # --- 4. 現在時刻での予測グリッドの準備 ---
        if isinstance(last_timestamp, str):
            current_time = datetime.fromisoformat(last_timestamp)
        elif isinstance(last_timestamp, datetime):
            current_time = last_timestamp
        else:
            current_time = datetime.fromtimestamp(last_timestamp)

        current_time_numeric = current_time.timestamp()
        T_grid = np.full(X_pred_grid.shape, current_time_numeric)
        pred_coords = np.array([X_pred_grid.ravel(), Y_pred_grid.ravel(), T_grid.ravel()]).T

        # --- 5. GPRモデルの実行 ---
        _length_scale_space = float(parameter_data.get("parameters").get("length_scale_space")) 
        _length_scale_time = float(parameter_data.get("parameters").get("length_scale_time")) 
        _sigma_0 = float(parameter_data.get("parameters").get("sigma"))         
        kernel = Create_Kernel.SpatioTemporalKernel(
            length_scale_space=_length_scale_space,
            length_scale_time=_length_scale_time,
            sigma_0=_sigma_0
        )



        gp = GaussianProcessRegressor(kernel=kernel, alpha=1e-10, optimizer=None)
        gp.fit(X_train, y_train_centered)

        y_pred_f, sigma_cov = gp.predict(pred_coords, return_cov=True)

        # 結果のリシェイプ
        y_pred_map = y_pred_f.reshape(X_pred_grid.shape) + avg_y
        sigma_map = np.sqrt(np.diag(sigma_cov)).reshape(X_pred_grid.shape)

        # --- 6. ロボット位置の取得 ---
        current_x = int(round(last_robot_position['x']))
        current_y = int(round(last_robot_position['y']))

        # 未来位置は現在位置と同じとする（path planningで決定される）
        future_x = current_x
        future_y = current_y

        # --- 7. 結果の格納 ---
        voxel_predictions = []
        timestamp_str = current_time.isoformat()

        for i in range(X_pred_grid.shape[0]):
            for j in range(X_pred_grid.shape[1]):
                voxel_predictions.append({
                    "timestamp": timestamp_str,
                    "x": int(X_pred_grid[i, j]),
                    "y": int(Y_pred_grid[i, j]),
                    "z": 0,  # 2D可視化のためzは0と仮定
                    "predicted_rssi": round(float(y_pred_map[i, j]), 2),
                    "predicted_sigma": round(float(sigma_map[i, j]), 2)

                })

        robot_destination_data = [
            {
                "timestamp": timestamp_str,                              
                "current_robot_x": current_x,
                "current_robot_y": current_y,
                "future_robot_x": future_x,
                "future_robot_y": future_y,
                "log": "gpr_interpolation_v1"
            }
        ]        

        print(f"[GPR] Generated {len(voxel_predictions)} prediction points")
        return voxel_predictions, robot_destination_data

    except Exception as e:
        print(f"[GPR] Error during interpolation: {e}")
        import traceback
        traceback.print_exc()
        return None


async def robot_control(result_voxel_data,last_robot_position,last_timestamp):
    """
    Robot制御部：
        pr.py(データ補間部)の結果を直接受け取り、
        path_planning.pyを実行し、結果をMongoDBに格納する非同期関数
    """

    # 補間voxelデータの有無確認
    if not result_voxel_data:
        return None

    # print(f"Latest_Raw_Data: {result_voxel_data}")
    # ↓-------------------------------------------------------------------------
    #
    # path_planning実行は、この間に記入
    #    INPUT：パラメータと生データ
    #    OUTPUT：補間voxelデータ
    #
    # ↑-------------------------------------------------------------------------
    
    # 仮データ(目的地データ)
    # path planningの実行結果の目的地データを変数：return_destination_dataへ格納
    #now = datetime.now()
    #TODAY_DATE = now.strftime("%Y-%m-%dT%H:%M:%S")
    return_destination_data = [
        {
            "timestamp": last_timestamp,                              
            "current_robot_x": 99, 
            "current_robot_y": 98,
            "future_robot_x": 51,
            "future_robot_y": 50,
            "log": "LogText1"
        }
    ]
    return return_destination_data

async def consume_tasks_data_interpolation():
    """
    データ補間部：
        全体制御部からタスクを受信し、結果を返信する。
        取得した生データ(row_data)を基に、GRR(gpr.py)の実行し、実行結果の
        補間voxelデータ(voxel_data)をRobot制御部(robot_control)に渡す。
    """
    try:
        # MongoDBクライアントを初期化し、各コレクションハンドルを取得
        mongo_client = AsyncIOMotorClient(MONGO_URI)
        db = mongo_client[MONGO_DB_NAME]
        raw_data = db[MONGO_RAW_DATA]  # AsyncIOMotorCollection object
        voxel_data = db[MONGO_VOXEL_DATA]
        destination_data = db[MONGO_DESTINATION_DATA] 
        
        #timestamp_dest_wk = timestamp_voxel_wk = "0000-00-00T00:00:00"
        
        print(f"MongoDB connected to DB '{MONGO_DB_NAME}'.")

        connection = await aio_pika.connect_robust(RABBITMQ_URI)
        async with connection:
            channel = await connection.channel()
            task_queue = await channel.declare_queue(QUEUE_FROM_OVERALL_CONTROL)
            exchange = channel.default_exchange

            print("Starting services...")
            print("データ補間部起動中...To exit press CTRL+C")

            async with task_queue.iterator() as queue_iter:
                async for message in queue_iter:
                    async with message.process():
                        parameter_data = json.loads(message.body)
                        action = parameter_data.get("task")
                        print(f"\nReceived result from [Queue: {QUEUE_FROM_OVERALL_CONTROL}]: {action}")

                        # 全体制御部へ補間指示受け取り完了の送信
                        result_message = {
                            "source": "data_interpolation",
                            "status": "completed"
                        }
                        await exchange.publish(
                            aio_pika.Message(body=json.dumps(result_message, cls=JSONEncoderWithObjectId).encode()),
                            routing_key=QUEUE_TO_OVERALL_CONTROL,
                        )
                        print(f"\n[data_interpolation] Sent final result to queue '{QUEUE_TO_OVERALL_CONTROL}' (for overall_control).")
                        print("-" * 20)

                        # 計算方法(モード)取得
                        mode = parameter_data.get("parameters").get("計算手法")        
                        if mode == 'auto_mode':
                            await auto_mode_processing()

                        elif mode =='manual_mode':
                            await manual_mode_processing(raw_data,voxel_data,destination_data,parameter_data)


        mongo_client.close()
    except Exception as e:
        print(f"[data_interpolation] An error occurred: {e}")

if __name__ == '__main__':
    try:
        asyncio.run(consume_tasks_data_interpolation())
    except KeyboardInterrupt:
        print("[data_interpolation] Server shutdown initiated.")
