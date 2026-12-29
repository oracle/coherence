#!/usr/bin/env python3
#
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
#
"""Bounded S4 advertised-near supplement; independent of the original matrix."""
import hashlib
from pathlib import Path
import time

import scenario as h


def near_lane(config, host, port, run_id, protocol_mode, fmt, storage,
              roles, role_protocols, output, progress=None):
    limits = config['limits']
    deadline = time.monotonic() + limits['laneMs'] / 1000
    evidence = {'kind': 'advertised-near-only', 'format': fmt, 'storage': storage,
                'protocolMode': protocol_mode, 'cases': [], 'sessions': [],
                'baseHarnessSha256': h.digest(Path(h.__file__)),
                'supplementSha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest()}
    sessions = []
    failed = False

    def remaining():
        left = int((deadline - time.monotonic()) * 1000)
        if left <= 0:
            raise TimeoutError('near supplement deadline expired')
        return min(left, limits['operationMs'])

    def save():
        if progress:
            progress(evidence)

    def check_read(result, value, label, present=True):
        if result.get('present') is not present:
            raise h.Failure(f'{label}: wrong presence: {result!r}')
        if present and result.get('value') != h.integer_for(fmt, value):
            raise h.Failure(f'{label}: wrong value: {result!r}')
        return result

    def checked_near(sub, value, label, present=True):
        # Require the first read after event delivery or acknowledged restore.
        # Do not hide a stale value by polling it away.
        return check_read(sub.ok('nearGet', {'key': 'k'}, remaining()), value, label, present)

    try:
        for index, name in enumerate(('python', 'go', 'javascript')):
            case = {'client': name, 'checks': {}}
            evidence['cases'].append(case)
            cache = f'{storage}-s4-{run_id}{index}-scores'
            sub = h.launch_spec(config, name, host, port, cache, fmt, 'subscriber', output, f'near{index}')
            sessions.append(sub)
            protocol = 'v1' if protocol_mode == 'mixed' and name != 'javascript' else 'v0'
            cfg = config['clients'][name]
            hello = sub.hello(protocol, fmt, 'subscriber', remaining(), cfg['helloName'], cfg['revision'])
            case.update(cache=cache, protocol=protocol, hello=hello)
            advertised = hello['capabilities'].get('nearCache') is True
            required = config['clients'][name]['nearFormats']
            if advertised != (fmt in required):
                raise h.Failure(f'{name}: near capability changed: {advertised}, expected {required}')
            if not advertised:
                case['status'] = 'not-advertised'
                sub.close(limits['cleanupMs'])
                save()
                continue
            java = h.launch_spec(config, 'javaReference', host, port, cache, 'pof', 'reader', output, f'near{index}')
            sessions.append(java)
            jcfg = config['clients']['javaReference']
            case['javaHello'] = java.hello('v1' if protocol_mode == 'mixed' else 'v0', 'pof', 'reader',
                                         remaining(), jcfg['helloName'], jcfg['revision'])
            java.ok('put', {'key': 'k', 'value': h.integer_for('pof', 12)}, remaining())
            sid = f'near-{run_id}-{index}'
            filters = [{'id': mask, 'predicate': {'kind': 'greaterThan', 'threshold': h.integer_for(fmt, 10)},
                        'mask': mask, 'lite': mask == 20} for mask in (20, 41)]
            registered = sub.ok('subscribe', {'subscriptionId': sid, 'filters': filters, 'view': True}, remaining())
            if registered.get('acknowledged') is not True or registered.get('viewReady') is not True:
                raise h.Failure(f'near subscription not ready: {registered!r}')
            generation = registered['generation']
            case['checks']['subscribe'] = registered
            case['checks']['warm'] = checked_near(sub, 12, 'warm')
            case['checks']['repeat'] = checked_near(sub, 12, 'repeat')
            java.ok('put', {'key': 'k', 'value': h.integer_for('pof', 13)}, remaining())
            event, cursor = h.wait_event(sub, sid, generation, 0, 'k', 41, 'update',
                                        h.event_value(fmt, True, 12), h.event_value(fmt, True, 13), remaining())
            case['checks']['updateEvent'] = event
            case['checks']['updatedNear'] = checked_near(sub, 13, 'after update')
            interrupted = sub.ok('interrupt', {'subscriptionId': sid}, remaining())
            if interrupted.get('state') != 'interrupted' or interrupted.get('reconnectHeld') is not True:
                raise h.Failure(f'near reconnect not held: {interrupted!r}')
            case['checks']['interrupt'] = interrupted
            case['checks']['heldNear'] = sub.expect_error('nearGet', {'key': 'k'}, 'INTERRUPTED', remaining())
            case['checks']['heldView'] = sub.expect_error('snapshot', {'subscriptionId': sid}, 'INTERRUPTED', remaining())
            java.ok('put', {'key': 'k', 'value': h.integer_for('pof', 25)}, remaining())
            proof = java.ok('get', {'key': 'k'}, remaining())
            if proof.get('present') is not True or proof.get('value') != h.integer_for('pof', 25):
                raise h.Failure(f'Java held-gap write mismatch: {proof!r}')
            case['checks']['heldJavaRead'] = proof
            resumed = sub.ok('resume', {'subscriptionId': sid}, remaining())
            if resumed.get('state') != 'ready' or resumed.get('viewReady') is not True or resumed.get('generation') == generation:
                raise h.Failure(f'near restore not ready: {resumed!r}')
            case['checks']['resume'] = resumed
            case['checks']['recoveredNear'] = checked_near(sub, 25, 'after restore')
            _, agreement = h.converged_snapshot(sub, java, sid,
                {'kind': 'greaterThan', 'threshold': h.integer_for('pof', 10)}, fmt,
                'near-post-resume', limits['eventWaitMs'], remaining)
            case['checks']['viewAgreement'] = agreement
            generation = resumed['generation']
            _, cursor = h.event_drain(sub, sid, generation, 0, 0, remaining())
            java.ok('remove', {'key': 'k'}, remaining())
            event, cursor = h.wait_event(sub, sid, generation, cursor, 'k', 20, 'delete',
                                        h.event_value(fmt, True, 25), h.event_value(fmt, False), remaining())
            case['checks']['deleteEvent'] = event
            case['checks']['removedNear'] = checked_near(sub, None, 'after remove', False)
            java.ok('put', {'key': 'k', 'value': h.integer_for('pof', 31)}, remaining())
            event, cursor = h.wait_event(sub, sid, generation, cursor, 'k', 41, 'insert',
                                        h.event_value(fmt, False), h.event_value(fmt, True, 31), remaining())
            case['checks']['insertEvent'] = event
            case['checks']['reinsertedNear'] = checked_near(sub, 31, 'after reinsert')
            case['checks']['unsubscribe'] = sub.ok('unsubscribe', {'subscriptionId': sid}, remaining())
            if case['checks']['unsubscribe'].get('acknowledged') is not True:
                raise h.Failure('near unsubscribe not acknowledged')
            java.close(limits['cleanupMs'])
            sub.close(limits['cleanupMs'])
            case['status'] = 'passed'
            save()
        return evidence
    except Exception as error:
        failed = True
        evidence['failure'] = {'type': type(error).__name__, 'message': str(error)}
        save()
        raise
    finally:
        errors = []
        for session in reversed(sessions):
            if not session.closed:
                try:
                    session.close(limits['cleanupMs'])
                except Exception as error:
                    session.kill()
                    session.dispose()
                    errors.append({'session': session.name, 'error': str(error)})
            evidence['sessions'].append({'name': session.name, 'pid': session.process.pid,
                                        'returncode': session.process.poll(),
                                        'stderr': bytes(session.stderr_tail).decode('utf-8', 'replace')})
        evidence['cleanupFailures'] = errors
        save()
        if errors and not failed:
            raise h.Failure(f'near cleanup failures: {errors!r}')
