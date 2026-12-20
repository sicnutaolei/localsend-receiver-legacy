#!/usr/bin/env python3
"""Protocol-level regression tests for LocalSend Receiver.

Requires:
  - the receiver service is running on the device (Confirm before receive OFF)
  - adb is available on PATH
"""
import argparse
import hashlib
import http.client
import json
import os
import ssl
import subprocess
import sys
import tempfile
import time


def request(host, port, method, path, body=None, content_type=None):
    context = ssl._create_unverified_context()
    conn = http.client.HTTPSConnection(host, port, context=context, timeout=10)
    headers = {}
    if content_type:
        headers['Content-Type'] = content_type
    conn.request(method, path, body=body, headers=headers)
    response = conn.getresponse()
    data = response.read()
    conn.close()
    return response.status, data


def pull_file(adb, remote, local):
    result = subprocess.run([adb, 'pull', remote, local],
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    return result.returncode == 0


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--host', default='192.168.2.213')
    parser.add_argument('--port', type=int, default=53317)
    parser.add_argument('--adb', default='adb')
    parser.add_argument('--device-dir', default='/sdcard/Download/LocalSend')
    args = parser.parse_args()

    name = 'proto-%d-%s.txt' % (int(time.time()), os.urandom(3).hex())
    content = ('protocol test %s\n' % name).encode()
    sha = hashlib.sha256(content).hexdigest()
    session_id = None
    token = None
    results = []

    def check(label, passed, detail=''):
        results.append((label, bool(passed), detail))
        print('%-28s %s %s' % (label, 'PASS' if passed else 'FAIL', detail))

    # 1. info
    status, data = request(args.host, args.port, 'GET', '/api/localsend/v2/info')
    info_ok = status == 200
    if info_ok:
        info = json.loads(data.decode())
        info_ok = 'alias' in info and 'fingerprint' in info and 'version' in info
    check('GET /info', info_ok, 'HTTP %s' % status)

    # 2. register
    register_body = json.dumps({
        'alias': 'protocol-test', 'version': '2.0', 'deviceModel': 'PC',
        'deviceType': 'desktop', 'fingerprint': 'test-fingerprint',
        'port': args.port, 'protocol': 'https', 'download': False,
    }, separators=(',', ':'))
    status, data = request(args.host, args.port, 'POST', '/api/localsend/v2/register',
                           register_body, 'application/json')
    register_ok = status == 200
    if register_ok:
        reg = json.loads(data.decode())
        register_ok = 'alias' in reg and 'fingerprint' in reg
    check('POST /register', register_ok, 'HTTP %s' % status)

    # 3. prepare-upload (valid)
    prepare_body = json.dumps({
        'info': {'alias': 'protocol-test', 'version': '2.0', 'deviceModel': 'PC',
                 'deviceType': 'desktop', 'fingerprint': 'test-fingerprint',
                 'port': args.port, 'protocol': 'https', 'download': False},
        'files': {'f1': {'id': 'f1', 'fileName': name, 'size': len(content),
                         'fileType': 'text/plain', 'sha256': sha}},
    }, separators=(',', ':'))
    status, data = request(args.host, args.port, 'POST',
                           '/api/localsend/v2/prepare-upload', prepare_body,
                           'application/json')
    prepare_ok = status == 200
    if prepare_ok:
        parsed = json.loads(data.decode())
        session_id = parsed.get('sessionId')
        token = parsed.get('files', {}).get('f1')
        prepare_ok = bool(session_id and token)
    check('POST /prepare-upload', prepare_ok, 'HTTP %s' % status)

    # 4. upload (valid)
    if prepare_ok:
        path = '/api/localsend/v2/upload?sessionId=%s&fileId=f1&token=%s' % (session_id, token)
        status, data = request(args.host, args.port, 'POST', path, content,
                               'application/octet-stream')
        check('POST /upload (valid)', status == 200 and data == b'', 'HTTP %s' % status)

        remote = args.device_dir + '/' + name
        with tempfile.TemporaryDirectory() as tmp:
            local = os.path.join(tmp, name)
            pulled = pull_file(args.adb, remote, local)
            if pulled:
                with open(local, 'rb') as fh:
                    saved = fh.read()
                check('device file content', saved == content, 'bytes=%d' % len(saved))
            else:
                check('device file content', False, 'adb pull failed')

        # 5. bad token -> 403
        bad_path = '/api/localsend/v2/upload?sessionId=%s&fileId=f1&token=bad' % session_id
        status, data = request(args.host, args.port, 'POST', bad_path, content,
                               'application/octet-stream')
        check('POST /upload bad token', status == 403, 'HTTP %s %s' % (status, data.decode()))
    else:
        check('POST /upload (valid)', False, 'prepare failed')
        check('device file content', False, 'prepare failed')
        check('POST /upload bad token', False, 'prepare failed')

    # 6. checksum mismatch -> 422
    bad_name = 'badsha-%d-%s.txt' % (int(time.time()), os.urandom(3).hex())
    bad_prepare = json.dumps({
        'info': {'alias': 'protocol-test', 'version': '2.0'},
        'files': {'f2': {'id': 'f2', 'fileName': bad_name, 'size': len(content),
                         'fileType': 'text/plain', 'sha256': '0' * 64}},
    }, separators=(',', ':'))
    status, data = request(args.host, args.port, 'POST',
                           '/api/localsend/v2/prepare-upload', bad_prepare,
                           'application/json')
    bad_ok = status == 200
    bad_session = None
    bad_token = None
    if bad_ok:
        parsed = json.loads(data.decode())
        bad_session = parsed.get('sessionId')
        bad_token = parsed.get('files', {}).get('f2')
        bad_ok = bool(bad_session and bad_token)
    if bad_ok:
        bad_path = ('/api/localsend/v2/upload?sessionId=%s&fileId=f2&token=%s'
                    % (bad_session, bad_token))
        status, data = request(args.host, args.port, 'POST', bad_path, content,
                               'application/octet-stream')
        check('POST /upload bad sha', status == 422, 'HTTP %s' % status)
        with tempfile.TemporaryDirectory() as tmp:
            pulled = pull_file(args.adb, args.device_dir + '/' + bad_name,
                               os.path.join(tmp, bad_name))
        check('bad sha file removed', not pulled, 'not on device' if not pulled else 'still exists')

        status, data = request(args.host, args.port, 'POST',
                               '/api/localsend/v2/cancel?sessionId=%s' % bad_session)
        check('POST /cancel', status == 200, 'HTTP %s' % status)
    else:
        check('POST /upload bad sha', False, 'prepare failed')
        check('bad sha file removed', False, 'prepare failed')
        check('POST /cancel', False, 'prepare failed')

    failed = [r for r in results if not r[1]]
    print('\n%s passed, %s failed' % (len(results) - len(failed), len(failed)))
    return 1 if failed else 0


if __name__ == '__main__':
    sys.exit(main())
