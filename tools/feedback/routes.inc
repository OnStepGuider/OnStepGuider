# Include in the designated TLS server only. Mount only this socket directory into OpenResty.
location ~ ^/v1/(usage|bugs)$ {
    access_log off;
    error_log /dev/null crit;
    if ($request_method != POST) { return 405; }
    if ($request_uri !~ "^/v1/(usage|bugs)$") { return 400; }
    if ($http_content_encoding != "") { return 415; }
    if ($http_content_length = "") { return 411; }
    client_max_body_size 64k;
    client_body_buffer_size 80k;
    client_body_timeout 8s;
    keepalive_timeout 10s;
    keepalive_requests 32;
    send_timeout 8s;
    limit_req zone=onstep_bug_ip_limit burst=2 nodelay;
    limit_req zone=onstep_bug_site_limit burst=5 nodelay;
    limit_req zone=onstep_ip burst=5 nodelay;
    limit_req zone=onstep_site burst=12 nodelay;
    limit_req_status 429;
    limit_conn onstep_inflight 4;
    limit_conn onstep_site_inflight 16;
    limit_conn_status 429;
    proxy_pass_request_headers off;
    proxy_set_header Host localhost;
    proxy_set_header Content-Type $content_type;
    proxy_set_header Content-Length $content_length;
    proxy_request_buffering on;
    proxy_next_upstream off;
    proxy_connect_timeout 2s;
    proxy_send_timeout 8s;
    proxy_read_timeout 10s;
    proxy_redirect off;
    proxy_cache off;
    proxy_pass http://unix:/www/.onstep-run/feedback.sock;
}
