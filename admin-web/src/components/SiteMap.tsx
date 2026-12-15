import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import { useEffect, useRef, useState } from 'react';
import { centroid } from '../geo';
import type { LatLng, SitePlan } from '../types';
import { clusterPoints, type LiveState } from '../liveLocation';

export type ZoneLabel = { title: string; lines?: string[]; alert?: boolean };

type Props = {
  plan: SitePlan;
  center: LatLng | null;
  /** 동 이름별 표시. 색 진하기로 숫자를 나타내지 않는다(히트맵 금지). 호출 중인 동만 빨간 테두리. */
  labels?: Record<string, ZoneLabel>;
  /** 그리는 중인 점들과 대상 */
  draft?: { points: LatLng[]; kind: 'boundary' | 'zone' } | null;
  selectedZoneId?: string | null;
  onMapClick?: (p: LatLng) => void;
  onDraftMove?: (index: number, p: LatLng) => void;
  onZoneClick?: (id: string) => void;
  height?: number | string;
  /** 바탕 지도 타일. false면 경계와 동 윤곽만 흰 바탕에, 'faint'면 흐린 회색으로 깐다 */
  tiles?: boolean | 'faint';
  /** 작업자 점(실시간 위치 도면). 화면 24px 안에 모인 점은 숫자 원으로 묶는다 */
  markers?: MapMarker[];
  onMarkerClick?: (id: string) => void;
  /** 이 점으로 지도를 옮긴다 */
  focusId?: string | null;
  /** 값이 바뀌면 부지에 다시 맞춘다 */
  fitKey?: number;
};

export type MapMarker = { id: string; at: LatLng; state: LiveState; name: string; ringM: number | null; label: boolean; selected: boolean; faded: boolean };

const ll = (p: LatLng): L.LatLngExpression => [p.latitude, p.longitude];
const toP = (x: L.LatLng): LatLng => ({ latitude: x.lat, longitude: x.lng });

export function SiteMap({ plan, center, labels, draft, selectedZoneId, onMapClick, onDraftMove, onZoneClick, height = 420, tiles = true, markers, onMarkerClick, focusId, fitKey }: Props) {
  const box = useRef<HTMLDivElement>(null);
  const map = useRef<L.Map | null>(null);
  const layer = useRef<L.LayerGroup | null>(null);
  const people = useRef<L.LayerGroup | null>(null);
  const tileLayer = useRef<L.TileLayer | null>(null);
  const [zoom, setZoom] = useState(0);
  const [openGroup, setOpenGroup] = useState<string | null>(null);
  const fitted = useRef(false);
  const fit = useRef<() => void>(() => {});
  const handlers = useRef({ onMapClick, onDraftMove, onZoneClick, onMarkerClick });
  handlers.current = { onMapClick, onDraftMove, onZoneClick, onMarkerClick };

  useEffect(() => {
    if (!box.current || map.current) return;
    const m = L.map(box.current, { zoomControl: true, attributionControl: true, doubleClickZoom: false, maxZoom: 21 });
    tileLayer.current = L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19,
      attribution: '&copy; OpenStreetMap contributors',
    });
    L.control.scale({ imperial: false, position: 'bottomright' }).addTo(m);
    m.setView(center ? ll(center) : [37.5665, 126.978], center ? 17 : 12);
    m.on('click', (e: L.LeafletMouseEvent) => handlers.current.onMapClick?.(toP(e.latlng)));
    // 사람이 지도를 움직이기 전까지는 크기가 바뀔 때마다 부지에 다시 맞춘다
    const touched = () => (fitted.current = true);
    box.current.addEventListener('wheel', touched, { passive: true });
    m.on('dragstart', touched);
    m.zoomControl?.getContainer()?.addEventListener('click', touched);
    layer.current = L.layerGroup().addTo(m);
    people.current = L.layerGroup().addTo(m);
    m.on('zoomend', () => {
      setZoom(m.getZoom());
      setOpenGroup(null);
    });
    map.current = m;
    const ro = new ResizeObserver(() => {
      m.invalidateSize();
      if (!fitted.current) fit.current();
    });
    ro.observe(box.current);
    return () => {
      ro.disconnect();
      m.remove();
      map.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const m = map.current, g = layer.current;
    if (!m || !g) return;
    g.clearLayers();

    if (plan.boundary.length >= 2) {
      L.polygon(plan.boundary.map(ll), { color: '#14181C', weight: 2, dashArray: '6 5', fill: false, interactive: false }).addTo(g);
    }
    for (const z of plan.zones) {
      const lab = labels?.[z.name];
      const selected = z.id === selectedZoneId;
      const poly = L.polygon(z.polygon.map(ll), {
        color: lab?.alert ? '#C4161C' : selected ? '#14181C' : '#4A535C',
        weight: lab?.alert || selected ? 3 : 1.5,
        fillColor: '#14181C',
        fillOpacity: selected ? 0.12 : 0.04,
      }).addTo(g);
      poly.on('click', (e) => {
        if (handlers.current.onZoneClick) {
          L.DomEvent.stopPropagation(e);
          handlers.current.onZoneClick(z.id);
        }
      });
      const html = `<div class="zl${lab?.alert ? ' zl-alert' : ''}"><b>${esc(lab?.title ?? z.name)}</b>${(lab?.lines ?? []).map((t) => `<span>${esc(t)}</span>`).join('')}</div>`;
      L.marker(ll(centroid(z.polygon)), { icon: L.divIcon({ className: 'zl-wrap', html, iconSize: undefined }), interactive: false }).addTo(g);
    }

    if (draft && draft.points.length) {
      const pts = draft.points.map(ll);
      const color = draft.kind === 'boundary' ? '#14181C' : '#4A535C';
      const shape = draft.points.length >= 3 ? L.polygon(pts, { color, weight: 2, fillOpacity: 0.08 }) : L.polyline(pts, { color, weight: 2 });
      shape.addTo(g);
      draft.points.forEach((p, i) => {
        const mk = L.marker(ll(p), {
          draggable: true,
          icon: L.divIcon({ className: 'vx-wrap', html: `<div class="vx${i === 0 ? ' vx-first' : ''}">${i + 1}</div>`, iconSize: [22, 22], iconAnchor: [11, 11] }),
        }).addTo(g);
        mk.on('drag', () => {
          const next = [...pts];
          next[i] = mk.getLatLng();
          shape.setLatLngs(next);
        });
        mk.on('dragend', () => handlers.current.onDraftMove?.(i, toP(mk.getLatLng())));
      });
    }

    fit.current = () => {
      const all = [...plan.boundary, ...plan.zones.flatMap((z) => z.polygon)];
      if (all.length >= 2) m.fitBounds(L.latLngBounds(all.map(ll)), { padding: [28, 28], animate: false });
    };
    if (!fitted.current) fit.current();
  }, [plan, labels, draft, selectedZoneId]);

  // 작업자 점. 확대 단계가 바뀌면 화면 거리가 달라지므로 다시 묶는다.
  useEffect(() => {
    const m = map.current, g = people.current;
    if (!m || !g) return;
    g.clearLayers();
    if (!markers?.length) return;
    for (const p of markers) {
      if (p.ringM) L.circle(ll(p.at), { radius: p.ringM, color: '#7D868F', weight: 1, dashArray: '4 4', fill: false, interactive: false }).addTo(g);
    }
    const byId = new Map(markers.map((p) => [p.id, p]));
    const groups = clusterPoints(markers.map((p) => {
      const pt = m.latLngToContainerPoint(ll(p.at));
      return { id: p.id, x: pt.x, y: pt.y, state: p.state, name: p.name };
    }));
    for (const group of groups) {
      const lead = byId.get(group.members[0].id)!;
      if (group.members.length === 1) {
        const mk = L.marker(ll(lead.at), {
          icon: L.divIcon({ className: 'pin-wrap', html: pinHtml(lead), iconSize: [0, 0] }),
          zIndexOffset: lead.state === 'calling' ? 1000 : lead.selected ? 500 : 0,
          title: lead.name,
        }).addTo(g);
        mk.on('click', () => handlers.current.onMarkerClick?.(lead.id));
        continue;
      }
      const members = group.members.map((x) => byId.get(x.id)!);
      const faded = members.every((x) => x.state === 'stale' || x.faded);
      const key = members.map((x) => x.id).join(',');
      const names = openGroup === key ? `<div class="pin-list">${members.map((x) => `<button data-id="${esc(x.id)}">${esc(x.name)}</button>`).join('')}</div>` : '';
      const mk = L.marker(ll(lead.at), {
        icon: L.divIcon({ className: 'pin-wrap', html: `<div class="pin-group${faded ? ' faded' : ''}">${members.length}</div>${names}`, iconSize: [0, 0] }),
        zIndexOffset: 800,
        title: members.map((x) => x.name).join(', '),
      }).addTo(g);
      mk.on('click', (e) => {
        const id = (e.originalEvent?.target as HTMLElement | null)?.dataset?.id;
        if (id) handlers.current.onMarkerClick?.(id);
        else setOpenGroup((o) => (o === key ? null : key));
      });
    }
  }, [markers, zoom, openGroup]);

  useEffect(() => {
    if (fitKey) fit.current();
  }, [fitKey]);

  // 바탕 지도. 공사 전 건물이 도면 밑에 비쳐 헷갈리므로 평소에는 흐리게(faint), 위치를 찾아 그릴 때만 또렷하게(true).
  useEffect(() => {
    const m = map.current, t = tileLayer.current;
    if (!m || !t) return;
    if (tiles === false) t.remove();
    else {
      if (!m.hasLayer(t)) t.addTo(m);
      t.setOpacity(tiles === 'faint' ? 0.35 : 1);
      t.getContainer()?.classList.toggle('tiles-faint', tiles === 'faint');
    }
  }, [tiles]);

  useEffect(() => {
    const p = focusId ? markers?.find((x) => x.id === focusId) : null;
    if (p && map.current) {
      fitted.current = true;
      map.current.panTo(ll(p.at), { animate: true });
    }
    // 점이 갱신될 때마다 다시 옮기지 않는다(사람이 지도를 움직였을 수 있다)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [focusId]);

  useEffect(() => {
    map.current?.invalidateSize();
  });

  return <div ref={box} className={`map${tiles === true ? '' : ' map-plain'}`} style={{ height }} />;
}

function pinHtml(p: MapMarker) {
  const cls = `pin pin-${p.state}${p.selected ? ' selected' : ''}${p.faded ? ' faded' : ''}`;
  const label = p.label || p.selected ? `<span class="pin-name">${esc(p.name)}</span>` : `<span class="pin-name hover">${esc(p.name)}</span>`;
  return `<div class="${cls}"><i></i>${label}</div>`;
}

function esc(s: string) {
  return s.replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]!);
}
