#!/usr/bin/env python3
"""Check redaction in the access log of the dedicated localhost gateway."""

from collections import Counter
from datetime import datetime, timezone
from pathlib import Path
import sys
import time
import urllib.error
import urllib.request
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'tools'))
import local_api_fixtures as local


def request_status(method, path, headers=None):
    request = urllib.request.Request(local.BASE_URL + path, method=method, headers=headers or {})
    try:
        response = local.HTTP.open(request, timeout=5)
    except urllib.error.HTTPError as failure:
        response = failure
    with response:
        response.read()
        return response.code


def main():
    local.check_target()
    started = datetime.now(timezone.utc).isoformat()
    session, quiz, metadata, control = (str(uuid.uuid4()) for _ in range(4))
    encoded_session = f'%{ord(session[0]):02X}{session[1:]}'
    headers = {'Referer': f'https://example.invalid/{metadata}', 'User-Agent': f'proxy-log-probe/{metadata}'}
    probes = (
        ('POST', f'/api/v2/live/sessions/{session}/resume?probe={metadata}'),
        ('GET', f'/api/v2/l%69ve/sessions/{encoded_session}/host/{quiz}/snapshot'),
    )
    expected = Counter()
    for method, uri in probes:
        status = request_status(method, uri, headers)
        local.require(status == 401, 'Expected the Live route to require authentication.')
        expected[f'"{method} /api/v2/live/[redacted] HTTP/1.1" {status} '] += 1

    health = f'/api/v1/health?probe={control}'
    local.require(request_status('GET', health) == 200, 'Expected the control health request to succeed.')
    until = time.monotonic() + 5
    while time.monotonic() < until:
        log = local.docker('logs', '--since', started, local.GATEWAY)
        if f'"GET {health} HTTP/1.1" 200 ' in log:
            break
        time.sleep(0.1)
    else:
        raise RuntimeError('The control request did not reach the ordinary access log.')

    visible = log.lower()
    protected = (session, encoded_session, quiz, metadata)
    local.require(all(value.lower() not in visible for value in protected),
                  'A Live identifier or request metadata reached the gateway access log.')
    local.require(all(log.count(record) >= count for record, count in expected.items()),
                  'The Live access log did not retain the methods and statuses.')
    print('Access log verified: two protected Live requests and one ordinary control request.')


if __name__ == '__main__':
    try:
        main()
    except (RuntimeError, OSError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
