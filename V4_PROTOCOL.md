# DG-LAB V4

## 参考

- [官方 WebSocket 服务](https://github.com/dungeonlab-open/dglab-websocket-server)
- [官方 V4 转发实现](https://github.com/dungeonlab-open/dglab-websocket-server/blob/main/v4-server.ts)
- [官方 SDK 与 V4 协议](https://github.com/dungeonlab-open/dglab-kit)

## 模块

`V4RelayServer` 负责连接标识、控制端与 APP 的归属关系、消息转发、心跳和断线通知。`V4Controller` 通过回环连接接入转发服务，维护 APP 和设备列表、RPC 请求及所选输出设备。`WebSocketService` 将这些事件投递到 Android 主线程。

无查询参数的连接成为控制端，带 `tid` 的连接成为该控制端的被控 APP。APP 连接成功时依次接收 `hello` 和 `controller_attached`，控制端接收 `client_attached`。中转服务支持多个控制端和 APP；车速联动使用一个固定的 COYOTE 3.0 设备。

## 二维码

APP 接入地址：`ws://车机IP:9999?tid=控制端ID`。

二维码内容为 `https://dungeon-lab.cn/s/?v=1&action=socket&url=` 加上百分号编码后的 APP 接入地址。

## 消息

控制端通过外层 `clientId` 指定 APP；APP 上行消息的来源标识由转发服务写入。

```json
{
  "type": "message",
  "clientId": "app-id",
  "data": {
    "t": "req",
    "reqId": "unique-request-id",
    "m": "device.op",
    "data": {"s": "slot-a", "t": 3, "c": 0, "p": 1, "d": 0, "im": true, "v": 5}
  }
}
```

- `s` 是字符串设备 `slotId`，`c: 0` 为 A 通道，`c: 1` 为 B 通道。
- `t: 3` 增减强度；`v` 可为负数。每个通道至多有一个待确认的强度调整。
- `t: 7` 将强度归零，`v` 只能为 `0`。
- `t: 0` 播放 COYOTE 3.0 波形，`v` 是八字节十六进制帧列表，每帧约 100ms。`d` 是毫秒时长，`im: true` 替换同设备、同通道、同任务类型的已有波形。
- `device.op.clear` 使用 `{ "s": "slot-a" }` 清除所选设备的任务。

RPC 响应携带 `t: "resp"`、对应的 `reqId`，以及 `result` 或字符串 `error`。设备任务回执在任务结束时返回，`reason` 为 `completed`、`cleared`、`replaced` 或 `cancelled`。波形超时预算为播放时长加 5 秒，普通请求为 5 秒。

设备状态通过 `devices.get`、`devices.snapshot`、`devices.patch` 和 `slots.patch` 维护。快照替换设备列表；插槽更新按 `slotId` 深度合并。强度调整完成后重新读取设备回报；若数值尚未变化，继续等待增量事件。取得更新后的回报值后，下一次车速更新再计算差值。5 秒内无有效反馈时停止输出。

## 连接生命周期

服务端每 30 秒发送业务 `heartbeat`，每 10 秒发送原生 WebSocket ping；连续三次未收到 pong 后清理连接。JSON `ping` 返回带时间戳的 `pong`。无 APP 接入的控制端在 5 分钟后超时。

控制端断开时向其 APP 发送 `controller_disconnected` 并用关闭码 `4000` 关闭连接；未知 `tid` 为 `4001`；控制端空闲超时为 `4002`。APP 断开时控制端接收 `client_disconnected`。

强度 RPC 结果不确定或超时时停止追加输出，并请求清除任务和归零。设备移除时清空待发送目标，不将联动切换到另一个设备。停止并重新启动服务可建立新的控制会话。
