# Local socket with no general proxy functionality. Only the existing data host may call it.
location ^~ /_tnv-publish/ {
    allow 13.42.147.134;
    deny all;
    limit_except GET { deny all; }
    access_log off;
    proxy_pass http://unix:/run/ternvane-index.sock:;
    proxy_pass_request_headers off;
    proxy_pass_request_body off;
    proxy_set_header Host ternvane.zhongjiehuang.com;
    proxy_set_header Content-Length "";
    proxy_connect_timeout 2s;
    proxy_read_timeout 23s;
    proxy_next_upstream off;
}
