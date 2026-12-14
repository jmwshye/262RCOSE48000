import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import { useEffect, useRef } from 'react';
import { centroid } from '../geo';
import type { LatLng, SitePlan } from '../types';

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
};

const ll = (p: LatLng): L.LatLngExpression => [p.latitude, p.longitude];
const toP = (x: L.LatLng): LatLng => ({ latitude: x.lat, longitude: x.lng });

export function SiteMap({ plan, center, labels, draft, selectedZoneId, onMapClick, onDraftMove, onZoneClick, height = 420 }: Props) {
  const box = useRef<HTMLDivElement>(null);
  const map = useRef<L.Map | null>(null);
  const layer = useRef<L.LayerGroup | null>(null);
  const fitted = useRef(false);
  const fit = useRef<() => void>(() => {});
  const handlers = useRef({ onMapClick, onDraftMove, onZoneClick });
  handlers.current = { onMapClick, onDraftMove, onZoneClick };

  useEffect(() => {
    if (!box.current || map.current) return;
    const m = L.map(box.current, { zoomControl: true, attributionControl: true, doubleClickZoom: false });
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19,
      attribution: '&copy; OpenStreetMap contributors',
    }).addTo(m);
    m.setView(center ? ll(center) : [37.5665, 126.978], center ? 17 : 12);
    m.on('click', (e: L.LeafletMouseEvent) => handlers.current.onMapClick?.(toP(e.latlng)));
    // 사람이 지도를 움직이기 전까지는 크기가 바뀔 때마다 부지에 다시 맞춘다
    const touched = () => (fitted.current = true);
    box.current.addEventListener('wheel', touched, { passive: true });
    m.on('dragstart', touched);
    m.zoomControl?.getContainer()?.addEventListener('click', touched);
    layer.current = L.layerGroup().addTo(m);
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

  useEffect(() => {
    map.current?.invalidateSize();
  });

  return <div ref={box} className="map" style={{ height }} />;
}

function esc(s: string) {
  return s.replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]!);
}
