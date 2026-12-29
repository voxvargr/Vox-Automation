"""Validate private-tailnet membership from trusted local Tailscale responses.

SPDX-License-Identifier: GPL-3.0-or-later.
"""
from __future__ import annotations

import ipaddress
import re

_LABEL = re.compile(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")


def _dns(value) -> str:
    if not isinstance(value, str) or not value or len(value) > 254:
        raise ValueError("Missing trusted MagicDNS identity")
    value = value.removesuffix(".").lower()
    if any(not _LABEL.fullmatch(label) for label in value.split(".")):
        raise ValueError("Invalid trusted MagicDNS identity")
    return value


def _member(name, suffix: str) -> str:
    name = _dns(name)
    ending = "." + suffix
    if not name.endswith(ending) or not _LABEL.fullmatch(name[:-len(ending)]):
        raise ValueError("Peer belongs to another tailnet")
    return name


def _addresses(value) -> list[str]:
    if not isinstance(value, list) or any(not isinstance(item, str) for item in value):
        raise ValueError("Missing trusted address list")
    for item in value:
        ipaddress.ip_address(item)
    return value


def private_peer(node: dict, status: dict, config: dict, remote_ip: str) -> str:
    """Require WhoIs and current netmap to agree before admitting any request.

    Node.StableTailnetID is self-only in Tailscale's protocol, so peer membership
    uses the control-provided MagicDNS suffix plus explicit sharing metadata.
    No request header, reverse DNS or client-provided name is used.
    """
    if not isinstance(node, dict) or not isinstance(status, dict):
        raise ValueError("Missing trusted identity")
    peer = node.get("StableID")
    if (not isinstance(peer, str) or not 1 <= len(peer) <= 128
            or any(ord(c) < 33 for c in peer) or node.get("IsJailed")
            or type(node.get("Sharer", 0)) is not int or node.get("Sharer", 0) != 0):
        raise ValueError("Shared or invalid peer")
    current, self_node, peers = status.get("CurrentTailnet"), status.get("Self"), status.get("Peer")
    if (status.get("BackendState") != "Running" or not isinstance(current, dict)
            or not isinstance(self_node, dict) or not isinstance(peers, dict)):
        raise ValueError("Current private tailnet is unavailable")
    suffix = _dns(current.get("MagicDNSSuffix"))
    if (self_node.get("ID", self_node.get("StableID")) != config.get("desktop_peer_id")
            or config.get("listen") not in _addresses(self_node.get("TailscaleIPs"))):
        raise ValueError("Desktop identity changed")
    _member(self_node.get("DNSName"), suffix)
    name = _member(node.get("Name"), suffix)
    candidates = [p for p in peers.values() if isinstance(p, dict)
                  and p.get("ID", p.get("StableID")) == peer]
    if len(candidates) != 1:
        raise ValueError("Peer is absent or ambiguous in the current netmap")
    actual = candidates[0]
    if (actual.get("InNetworkMap") is not True
            or type(actual.get("AltSharerUserID", 0)) is not int
            or actual.get("AltSharerUserID", 0) != 0
            or _member(actual.get("DNSName"), suffix) != name
            or remote_ip not in _addresses(actual.get("TailscaleIPs"))):
        raise ValueError("Peer is not a direct member of this private tailnet")
    # Retain the actual socket StableID as owner for every session/upload/job.
    if ipaddress.ip_address(remote_ip) not in ipaddress.ip_network("100.64.0.0/10"):
        raise ValueError("Not a direct Tailscale client")
    return peer
