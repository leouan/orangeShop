# 橙心小蔡

赣南脐橙微信小程序、浏览器顾客预览和网页商家后台。每箱 10 斤 ¥50 或 20 斤 ¥100，一笔订单选择一种重量及箱数，按箱数计价。

## 本地验收

1. 准备 JDK 17 和 Maven 3.6.3 或更新版本，运行 `./run-demo.sh`。首次启动在 `.local/postgres` 初始化 PostgreSQL，后续重启保留订单。
2. 打开 [顾客预览](http://127.0.0.1:8080/shop)。选 20 斤、2 箱，确认应付 ¥200。填写虚构的收货信息并点击「模拟付款」，记录订单号。
3. 打开 [商家后台](http://127.0.0.1:8080/admin/orders)。演示账号 `owner`，密码 `local-orchard-demo`。用订单号搜索，在详情核对实付及收货信息。从订单页下载 Excel 收货清单。可按北京时间填写付款起始日和结束日，日期可留空。
4. 在后台暂停销售，刷新顾客预览，确认显示「暂时无货」且无法提交新订单。恢复后可以购买。整个预览仅在本地演示环境启用，请使用虚构的收货信息。
5. 如需调试原生小程序，在微信开发者工具导入 `miniprogram/`，使用测试号或工具支持的本地调试方式。小程序演示配置访问同一台电脑上的 `http://127.0.0.1:8080`。

运行 `mvn test` 执行 PostgreSQL 集成测试。运行 `mvn package` 打包，产物为 `target/orange-shop-0.1.0.jar`。

## 正式接入准备

- 所属经营主体、小程序认证、支付权限和 AppID 绑定就绪后再安排微信支付真机联调。使用店主的微信支付商户号，并确认适用的微信发货信息上报和结算要求。线下仍由店主凭收货清单寄件。[小程序支付接入准备](https://pay.wechatpay.cn/doc/v3/merchant/4015459512)
- 正式环境启用 `prod`，配置独立 PostgreSQL、备案 HTTPS 域名、商家账号、商品资料、客服与隐私说明。将小程序切换到正式 AppID 和 HTTPS 源站，开启域名校验并设置 `demo: false`。
- 支付私钥、API v3 密钥与小程序 AppSecret 通过部署环境管理。微信通知端点为 `/api/wechat/payments` 和 `/api/wechat/refunds`。

| 设置 | 环境变量 |
| --- | --- |
| 运行环境 | `SPRING_PROFILES_ACTIVE=prod` |
| PostgreSQL | `SHOP_DB_URL`（JDBC URL）、`SHOP_DB_USER`、`SHOP_DB_PASSWORD` |
| 店主管理员 | `SHOP_ADMIN_USER`（默认 `owner`）、`SHOP_ADMIN_PASSWORD` |
| 小程序 | `SHOP_WECHAT_APP_ID`、`SHOP_WECHAT_APP_SECRET` |
| 支付商户 | `SHOP_WECHAT_MERCHANT_ID`、`SHOP_WECHAT_MERCHANT_SERIAL`、`SHOP_WECHAT_PRIVATE_KEY_PATH` |
| 微信支付公钥与解密 | `SHOP_WECHAT_PUBLIC_KEY_ID`、`SHOP_WECHAT_PUBLIC_KEY_PATH`、`SHOP_WECHAT_API_V3_KEY` |
| 对外地址 | `SHOP_PUBLIC_BASE_URL`（HTTPS 源站） |

## 收货地区数据

网页版和小程序共用本地省市区数据。区划快照来自 [zoning 3.2025.0](https://github.com/netnr/zoning/releases/tag/3.2025.0)，上游注明基于民政部国家地名信息库截至 2025 年 12 月 31 日的区划数据。项目保留中国大陆 31 个省级选项，直辖市合并其区县列表，无独立区县的城市直接选到市。
# orangeShop
