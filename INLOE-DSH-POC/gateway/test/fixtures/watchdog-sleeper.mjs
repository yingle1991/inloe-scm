// 看门狗/清扫测试用的惰性进程：收到 SIGTERM 不退出，只等 SIGKILL
process.on('SIGTERM', () => {});
setInterval(() => {}, 1000);
