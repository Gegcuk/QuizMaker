# Backend rollout and rollback

The deployment job is serialized on `production-backend`. It orders releases against the image serving the managed Nginx route and uses the artifact from the exact successful CI attempt on `master`. The same container that passes private readiness and a loopback HTTPS probe receives ordinary traffic. A failed switch restores traffic to the previous running container and records the release as failed. MySQL stays on the existing healthy service throughout.

## Prepare the target host before enabling the workflow

1. On the deployment host, inspect the effective TLS virtual host, including every route that reaches the backend. Confirm the existing healthy instance publishes `127.0.0.1:8080`, the other backend port `18080` and probe ports `18443` and `18444` are free, and the stable MySQL service and external volume pass the existing deployment check. Run the isolated drill below with sufficient capacity for two instances. Compare the result with available resources on the target host and check that the previous and next releases can use the shared schema and run their background tasks in parallel.
2. As the Nginx operator, install `server/backend/nginx-backend-rollout.conf` in the HTTP include directory and install `server/backend/nginx-rollout-control.sh` as `/usr/local/sbin/quizmaker-nginx-rollout`, owned by `root`, mode `0755`. Create root-owned `/etc/nginx/quizmaker` and initialize `backend-active.conf` to `server 127.0.0.1:8080;` with mode `0644`. The deploy account needs noninteractive `sudo` for the installed control only. The control accepts fixed operations, two allowed backend ports and a bounded probe marker. Keep the executable, Nginx configuration, PID file and probe log under operator control. No deployment job replaces these files from the release bundle.
3. In the existing public TLS virtual host, point all backend proxy locations to `quizmaker_backend`. Preserve path handling, forwarding headers, access logs and other Nginx settings. Add the following access log to the liveness location and the location that serves `/api/v1/api-summary`, alongside the site's existing access log. The log holds only the probe marker, loopback upstream and response status. Include it in the host's Nginx log rotation.

   ```nginx
   location = /actuator/health/liveness {
       proxy_pass http://quizmaker_backend;
       access_log /var/log/nginx/quizmaker-rollout.log quizmaker_rollout if=$quizmaker_log_rollout_probe;
       # Retain the site's normal access log and existing proxy settings here.
   }
   ```

4. Add a separate loopback-only TLS virtual host for candidate liveness. Use the canonical site's certificate chain and private key paths. Retain the public and private probe boundaries from the [health probe contract](health-probes.md).

   ```nginx
   server {
       listen 127.0.0.1:18443 ssl;
       listen 127.0.0.1:18444 ssl;
       server_name www.quizzence.com;

       ssl_certificate /operator/path/to/fullchain.pem;
       ssl_certificate_key /operator/path/to/privkey.pem;

       location = /actuator/health/liveness {
           proxy_pass http://$quizmaker_probe_backend;
           access_log /var/log/nginx/quizmaker-rollout.log quizmaker_rollout if=$quizmaker_log_rollout_probe;
       }
       location / { return 404; }
   }
   ```

5. Before the first automated switch, run `nginx -t`, reload the configuration and verify that public HTTPS still reaches the previous container. As the deploy account, run `sudo -n /usr/local/sbin/quizmaker-nginx-rollout check` and `sudo -n /usr/local/sbin/quizmaker-nginx-rollout workers`. The check rejects an unmanaged route or a configured `worker_shutdown_timeout`, which could close in-flight requests. Send a marked liveness probe and confirm the observed port:

   ```sh
   marker=$(python3 -c 'import uuid; print(uuid.uuid4().hex)')
   curl --fail --silent --show-error --max-time 15 \
     -H "X-QuizMaker-Rollout-Probe: $marker" https://www.quizzence.com/actuator/health/liveness
   sudo -n /usr/local/sbin/quizmaker-nginx-rollout verify "$marker" 8080
   ```

   Expect `{"status":"UP"}` and a successful `verify`. Repeat with a fresh marker for `/api/v1/api-summary` and expect HTTP 200 and the same upstream. Repeat the liveness probe against the private port with `--connect-to www.quizzence.com:443:127.0.0.1:18443` to verify the certificate, loopback listener and port mapping ahead of deployment. If the site routes through another host or either public marker cannot be matched, resolve the routing before permitting a switch. Retain the existing route if memory, the MySQL preflight, or restart compatibility is uncertain.

## Observe a switch or recover an interrupted job

1. Confirm the triggering CI run, exact artifact and old/new release identities in the job output. Before the switch, a candidate must be healthy, have the expected immutable image revision, and return `UP` through the loopback TLS listener for its slot. After switching, the job waits for a new accepting Nginx generation and verifies the public probe against the matching upstream and the original candidate's container ID.
2. The old worker generation keeps serving its in-flight requests after the switch. The deployer retires the old container only after those workers exit. If the wait runs out or retirement cannot be confirmed, leave the container available and investigate the inactive slot before the next rollout. The restore path likewise drains any requests sent to the brief candidate route before retiring it.
3. If the job reports **Rollback verified**, ordinary traffic is back on the old instance. The release remains failed. If the outcome is unverified or the job was interrupted, retain both containers. Pause other rollout activity. As the operator, read the managed port and run a fresh marked public probe. Compare the exact upstream with `docker ps` published ports and the running image revision. An on-disk route or image tag alone does not establish which instance is serving traffic.
4. To restore the previous route after confirming its container is still healthy, run `sudo -n /usr/local/sbin/quizmaker-nginx-rollout switch <previous-port>`. Verify the new Nginx worker generation and repeat the marked public probe with the previous port. If restoration is still uncertain, keep both containers and escalate with the release SHAs, probe stage and bounded outcome. If the report mentions retained restart settings, reconcile the private files with the identified serving release before resuming deployments. Keep these files out of reports.
5. For deferred retirement, confirm the current route and healthy backend from another marked probe. Confirm there are no draining workers left and identify the exact inactive container by loopback binding and image. Then stop and remove only that inactive container by ID. Leave MySQL, shared volumes, images and unrelated containers in place.

## Isolated drill

Run against disposable services, with dedicated container names, ports, storage and synthetic data. Record the tested source tree and image identities. Hold one representative request across the switch with a reached barrier, continue sending new requests, and verify the held request committed once. Check pre-switch refusal, a failure after candidate traffic was observed, and restored traffic on the same prior instance. Verify a failed rollback check leaves both instances available. Check that MySQL keeps the same instance and that probe diagnostics expose only operation, identity and outcome. Preserve the resulting local report with the release evidence.
