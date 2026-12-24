# Copyright (c) 2000, 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.

"""Exercise the rendered guide at narrow and wide widths with headless Chrome."""

import argparse
from pathlib import Path
import subprocess
import tempfile


CHECK = """
<script>
(() => {
    const menu = document.getElementById('contents');
    const mobile = innerWidth < 950;
    function check(ok, message) {
        if (!ok) throw Error(message);
    }
    function find(text) {
        const input = document.getElementById('search');
        input.value = text;
        input.dispatchEvent(new Event('input'));
        return [...document.querySelectorAll('#matches a')];
    }
    check(menu.open !== mobile, 'initial layout');
    check(document.documentElement.scrollWidth <= innerWidth, 'horizontal overflow');
    if (mobile) menu.querySelector('summary').click();
    for (const group of menu.querySelectorAll('nav details')) {
        group.open = true;
        for (const link of group.querySelectorAll('a')) {
            const box = link.getBoundingClientRect();
            check(box.height && box.left >= 0 && box.right <= innerWidth, 'clipped ' + link.hash);
            check(document.getElementById(link.hash.slice(1)), 'missing ' + link.hash);
        }
    }
    // Start where readers arrive and check the links they need inside the guide.
    function route(section, target) {
        const link = document.querySelector('#' + section + ' a[href="#' + target + '"]');
        check(link && document.getElementById(target), section + ' missing ' + target);
    }
    route('readme', 'message-types--what-does-type-42-mean');
    route('message-types', 'service-join--trace-the-admission-polls');
    route('message-types', 'service-join--locate-the-wait');
    route('readme', 'ownership-change--recognize-a-retry');
    route('readme', 'recovery--follow-the-two-ownership-rounds');
    route('readme', 'recovery--decide-whether-the-stores-are-sufficient');
    route('service-join', 'behavior--service-admission-polls');
    route('messaging', 'behavior--delivery-receipts');
    route('messaging', 'behavior--poll-closure');
    route('behavior', 'messaging--trace-two-recipients');
    route('single-key-put', 'behavior--put-result');
    route('recovery', 'behavior--retire-old-stores');
    route('extend', 'behavior--accept-a-pending-channel');
    route('extend', 'behavior--resume-a-cache-query');
    route('extend', 'behavior--commit-after-remote-reassignment');
    route('behavior', 'extend--compare-position-and-timestamp-seeks');
    route('topics', 'extend--move-a-topic-channel-through-extend');
    route('extend', 'behavior--open-a-peer-connection');
    route('ownership-change', 'behavior--scheduled-backup');
    route('ownership-change', 'behavior--transfer-response-and-confirmation');
    route('ownership-change', 'behavior--backup-handoff');
    route('behavior', 'ownership-change--trace-the-two-transfer-polls');
    route('behavior', 'ownership-change--trace-a-partial-query');
    route('recovery', 'behavior--snapshot-recovery-and-notification');
    route('topics', 'behavior--topic-storage-messages');
    route('liveness', 'behavior--probe-an-idle-transport');
    route('behavior', 'replicated-cache--trace-an-issuer-departure');
    route('topics', 'behavior--confirm-a-subscriber-assignment');
    route('behavior', 'extend--distinguish-proxy-messages-from-client-frames');
    route('behavior', 'transport--observe-a-live-tcmp-retransmission');
    route('behavior', 'recovery--inspect-backup-cleanup-after-a-mixed-result');
    route('grpc', 'behavior--grpc-stream-cancellation');
    route('grpc', 'behavior--select-a-grpc-aggregation-target');
    route('grpc', 'behavior--interpret-a-grpc-queue-offer');
    route('grpc', 'behavior--grpc-topic-commit');
    route('grpc', 'behavior--match-a-legacy-listener-reply');
    route('behavior', 'grpc--follow-a-topic-subscriber');
    route('behavior', 'grpc--separate-a-call-from-an-event-stream');
    route('replicated-cache', 'management--watch-a-model-owner-leave');
    route('service-join', 'admission-and-versions--lose-the-senior-during-a-join');
    route('ownership-change', 'put-trace--compare-scheduled-backup-with-transfer');
    route('recovery', 'recovery-trace--compare-ownership-data-and-replay');
    const diagrams = document.querySelectorAll('main figure');
    check(diagrams.length && [...diagrams].every(figure => {
        const svg = figure.querySelector('svg');
        return svg && svg.getBoundingClientRect().width && svg.getBoundingClientRect().height;
    }), 'missing or empty diagram');
    for (const [query, chapter] of [['ServiceJoinRequest', 'service-join'],
                                    ['postPriorResult', 'ownership-change'],
                                    ['getPartsRecovered', 'recovery']]) {
        check(find(query).some(a => a.hash.startsWith('#' + chapter + '-')), 'no route for ' + query);
    }
    check(!find('noSuchCoherenceSymbol123').length, 'unknown symbol');
    check(find('StorageConfirmRequest').length, 'symbol lookup');
    check(find('Grid -1').length, 'signed ID');
    for (const [id, name] of [[-7, 'NotifyMessageReceipt'], [-8, 'NotifyPollClosed']]) {
        const hits = find('PartitionedCache ' + id);
        check(hits.some(a => a.hash.startsWith('#grid-messages-') && a.textContent.includes(name)), name);
    }
    for (const [query, name] of [['PartitionedCache 38', 'TransferResponse'],
                                 ['PagedTopic 88', 'PartitionedQueryResponse'],
                                 ['ClusterService 33', 'MemberHeartbeat'],
                                 ['TransportService 33', 'Heartbeat'],
                                 ['SimpleCache 2', 'ResourceRemove'],
                                 ['PagedTopic 1002', 'SubscriberConfirmRequest']]) {
        check(find(query).some(a => a.hash.startsWith('#grid-messages-') && a.textContent.includes(name)), name);
    }
    for (const name of ['AcceptChannelResponse', 'ContinuousAggregationRequest', 'SeekRequest']) {
        check(find(name).some(a => a.hash.startsWith('#extend-messages-')
                && a.textContent.includes(name)), 'missing Extend registration for ' + name);
    }
    for (const name of ['ContinuousAggregationRequest', 'QueueOfferResult', 'SeekedPositions', 'MapListenerErrorResponse']) {
        check(find(name).some(a => a.hash.startsWith('#grpc-messages-')
                && a.textContent.includes(name)), 'missing gRPC descriptor for ' + name);
    }
    const rows = find('42').map(a => a.textContent).join(' ');
    for (const name of ['ServiceJoinRequest', 'OwnershipResponse', 'LeaseUpdateRequest']) {
        check(rows.includes(name), 'missing type 42 mapping for ' + name);
    }
    // Check the registry row reached by search, including inherited handlers.
    for (const [service, source, handler] of [
            ['ClusterService', 'Cluster.java', 'ClusterService.java'],
            ['PartitionedCache', 'PartitionedService.java', 'Message.java'],
            ['ReplicatedCache', 'ReplicatedCache.java', 'ReplicatedCache.java']]) {
        const hit = find(service + ' 42').find(a => a.hash.startsWith('#grid-messages-')
                && a.querySelector('small').textContent.endsWith(' · ' + service));
        check(hit, 'no Grid result for ' + service);
        const cells = document.getElementById(hit.hash.slice(1)).cells;
        const type = cells[1].querySelector('a');
        const receiver = cells[2].textContent.trim() === 'Same class' ? type : cells[2].querySelector('a');
        check(type?.pathname.endsWith('/' + source) && receiver?.pathname.endsWith('/' + handler),
                'wrong type or handler for ' + service);
    }
    const hits = find('PartitionedCache 42');
    check(hits.length === 1 && hits[0].textContent.includes('OwnershipResponse'), 'scoped ID');
    const link = hits[0];
    link.click();
    check(menu.open !== mobile, 'menu after navigation');
    check(location.hash === link.hash && document.querySelector(':target')?.matches('tr'), 'row target');
    find('');
    check(!menu.querySelector('details[hidden]'), 'restore groups');
    document.body.dataset.guideCheck = 'passed';
})();
</script>
"""


def check_preview(page, chrome):
    document = page.read_text(encoding="utf-8")
    for width in (600, 1200):
        with tempfile.TemporaryDirectory() as tmp:
            test = Path(tmp) / "check.html"
            test.write_text(document.replace("</body>", CHECK + "</body>"), encoding="utf-8")
            result = subprocess.run([
                chrome, "--headless", "--disable-background-networking", "--disable-extensions",
                "--no-first-run", "--user-data-dir=" + tmp, f"--window-size={width},850",
                "--enable-logging=stderr", "--dump-dom", test.as_uri()],
                capture_output=True, text=True, timeout=60)
            if result.returncode or '<body data-guide-check="passed">' not in result.stdout:
                raise ValueError(f"Navigation or search failed at {width}px\n{result.stderr[-3000:]}")
            print(f"Checked navigation, search and onboarding routes at {width}px")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("page", type=Path)
    parser.add_argument("--chrome", required=True)
    args = parser.parse_args()
    check_preview(args.page, args.chrome)
