# Nginx 配置示例

这里是可复用模板，不包含生产主机、域名或运维记录。真实参数与生成文件应保存在私有位置，不能提交到 Git。应用部署目录以 `/opt/miniwms` 为示例，可按环境调整。

## 渲染

设置 `WMS_SITE`（DNS 主机名）、`WMS_APP_PRIVATE_IP`（应用机 IPv4 地址）、`WMS_INGRESS_PRIVATE_IP`（入口机 IPv4 地址），然后运行：

```sh
python3 deploy/nginx/render-config.py --output deploy/private/nginx
```

也可使用 `--site`、`--app-ip`、`--ingress-ip` 参数。旧站跳转模板仅在额外设置 `WMS_LEGACY_SITE` 或 `--legacy-site` 时生成。不要直接安装带 `@@...@@` 占位符的模板。

## 配置用途

| 文件 | 用途 |
| --- | --- |
| `ingress.conf` | 入口 Nginx 主配置，TCP 转发并发送 PROXY protocol |
| `app-nginx.conf` | 应用 Nginx 主配置，记录客户端 IP 和直接对端 IP |
| `app-realip.conf` | 应用 `conf.d` 中的配置，仅信任入口机的 PROXY protocol 地址 |
| `app-production.conf` | 正式站点，安装为应用 `conf.d` 下的单个站点文件 |
| `app-http-bootstrap.conf` / `app-maintenance.conf` | 初始化或维护站点，与正式站点三选一 |
| `site.inc` | 应用站点公共配置，安装到 `/opt/miniwms/nginx/site.inc` |
| `app-preview.conf` | 可选的回环 HTTPS 验收站点 |
| `legacy-*.conf` / `legacy-site.inc` | 可选旧站跳转；旧 API 返回维护响应 |
| `maintenance.html` / `reload-nginx` | 维护页面及证书续期后的检查/重载钩子 |

渲染器只输出 `.conf` 和 `.inc`；维护页面和重载钩子按需从本目录复制。不要将所有生成的 `.conf` 一起放进 `conf.d`：主配置、旧站和互斥的站点配置须分别选择安装。

## 真实客户端 IP

入口的公网 80/443 接收普通 HTTP/TLS，转发到应用机内网地址的 18080/18444，并附带 PROXY protocol。应用机的公网 80/443 保留普通协议，支持直接访问；回环验收端口也不使用 PROXY protocol。

应用 Nginx 通过 `app-realip.conf` 的精确入口地址恢复 `$remote_addr`。访问日志以真实客户端地址开头，`peer=` 保留直接对端地址。向 API 转发时覆盖 `X-Forwarded-For` 和 `X-Real-IP`，不拼接客户端自报的地址；对外端口按 HTTP/HTTPS 传递 80/443，避免泄漏内部监听端口。Java 应用若需在 `getRemoteAddr()` 中使用该地址，还需单独配置对可信反向代理的支持。

内网专用端口应只允许入口机连接，不应映射到公网。不要将可信源扩展为整个内网或 `0.0.0.0/0`。应用 Nginx 需要 HTTP realip 模块，入口需要 stream 模块。

## 更新与验证

1. 在私有位置备份原配置。先安装应用端主配置、realip 配置、站点配置及公共 include，检查 `nginx -t` 后平滑重载。
2. 从入口机验证新内网监听可以接收带 PROXY protocol 的 HTTP 和 HTTPS 请求，再切换入口上游端口并启用 `proxy_protocol on`，检查配置后平滑重载。
3. 验证入口访问、应用公网直连、HTTP 跳转、静态资源、API 和日志。伪造 `X-Forwarded-For` 不应改变日志中的真实来源。
4. 如需回滚，先恢复入口原配置并重载，再恢复应用端配置。不要先移除仍被入口使用的监听端口。

真实主机清单、回滚备份位置、证书有效期和操作结果只记录在私有运维资料中。
