import { useEffect, useRef, useState } from 'react'

export type MapPlace = {
  id: number
  name: string
  detail: string
  latitude: number
  longitude: number
}

type MapInstance = {
  fitBounds: (bounds: unknown, options?: Record<string, number>) => void
  setCenter: (position: unknown) => void
  destroy: () => void
}

type MapConstructor = new (
  element: HTMLElement,
  options: Record<string, unknown>,
) => MapInstance

type LatLngConstructor = new (latitude: number, longitude: number) => unknown
type LatLngBoundsInstance = { extend: (coordinate: unknown) => void }
type LatLngBoundsConstructor = new () => LatLngBoundsInstance
type OverlayConstructor = new (options: Record<string, unknown>) => { setMap: (map: null) => void }
type EventApi = {
  addListener: (target: unknown, eventName: string, callback: (event: { coord: { x: number; y: number } }) => void) => unknown
  removeListener: (listener: unknown) => void
}

type NaverMaps = {
  Map: MapConstructor
  LatLng: LatLngConstructor
  LatLngBounds: LatLngBoundsConstructor
  Marker: OverlayConstructor
  Polyline: OverlayConstructor
  Event: EventApi
}

declare global {
  interface Window {
    naver?: { maps: NaverMaps }
  }
}

type NaverMapProps = {
  places: MapPlace[]
  start?: MapPlace
  end?: MapPlace
  routePoints?: Array<{ latitude: number; longitude: number }>
  buildingPlaces?: MapPlace[]
  selectedBuildingId?: number
  graphNodes?: Array<{ id: number; name: string; latitude: number; longitude: number }>
  graphEdges?: Array<{ id: number; startNodeId: number; endNodeId: number; indoor: boolean }>
  selectedEdgeId?: number
  onEdgeClick?: (id: number) => void
  compactMarkers?: boolean
  preserveViewport?: boolean
  focusPoint?: { latitude: number; longitude: number }
  onMapClick?: (latitude: number, longitude: number) => void
  onPlaceClick?: (id: number) => void
  onPlaceMove?: (id: number, latitude: number, longitude: number) => void
  onBuildingClick?: (id: number) => void
}

const EMPTY_ROUTE_POINTS: Array<{ latitude: number; longitude: number }> = []
const EMPTY_BUILDING_PLACES: MapPlace[] = []
const EMPTY_GRAPH_NODES: Array<{ id: number; name: string; latitude: number; longitude: number }> = []
const EMPTY_GRAPH_EDGES: NonNullable<NaverMapProps['graphEdges']> = []

function markerIcon(place: MapPlace, selected: boolean) {
  const color = selected ? '#335fda' : '#5f6b65'

  return {
    content: `
      <div class="naver-marker${selected ? ' selected' : ''}">
        <span style="background:${color}">${selected ? '●' : place.id}</span>
        <b>${escapeHtml(place.name)}</b>
      </div>
    `,
    anchor: { x: 15, y: 36 },
  }
}

function escapeHtml(value: string) {
  return value.replace(/[&<>"']/g, character => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#039;',
  })[character]!)
}

function NaverMap({
  places, start, end, routePoints = EMPTY_ROUTE_POINTS,
  buildingPlaces = EMPTY_BUILDING_PLACES, selectedBuildingId,
  graphNodes = EMPTY_GRAPH_NODES, graphEdges = EMPTY_GRAPH_EDGES,
  selectedEdgeId, onEdgeClick,
  compactMarkers = false,
  preserveViewport = false,
  focusPoint,
  onMapClick, onPlaceClick, onPlaceMove, onBuildingClick,
}: NaverMapProps) {
  const containerRef = useRef<HTMLDivElement>(null)
  const mapRef = useRef<MapInstance | null>(null)
  const [loadError, setLoadError] = useState(false)

  useEffect(() => {
    const container = containerRef.current
    const maps = window.naver?.maps

    if (!container || !maps) {
      setLoadError(true)
      return
    }

    setLoadError(false)
    const center = new maps.LatLng(37.54525, 126.96455)
    const map = new maps.Map(container, {
      center,
      zoom: 18,
      minZoom: 16,
      maxZoom: 21,
      mapTypeControl: false,
      scaleControl: true,
      logoControlOptions: { position: 2 },
    })
    mapRef.current = map
    return () => {
      mapRef.current = null
      map.destroy()
    }
  }, [])

  useEffect(() => {
    const maps = window.naver?.maps
    if (focusPoint && maps) {
      mapRef.current?.setCenter(new maps.LatLng(focusPoint.latitude, focusPoint.longitude))
    }
  }, [focusPoint])

  useEffect(() => {
    const map = mapRef.current
    const maps = window.naver?.maps
    if (!map || !maps) return
    const overlays: Array<{ setMap: (map: null) => void }> = []
    const listeners: unknown[] = []
    const bounds = new maps.LatLngBounds()

    places.forEach((place) => {
      const position = new maps.LatLng(place.latitude, place.longitude)
      const selected = place.id === start?.id || place.id === end?.id
      bounds.extend(position)
      const marker = new maps.Marker({
        position,
        map,
        zIndex: selected ? 50 : 30,
        clickable: Boolean(onPlaceClick),
        draggable: Boolean(onPlaceMove),
        title: `${place.name} · ${place.detail}`,
        icon: {
          ...markerIcon(place, selected),
          anchor: compactMarkers ? { x: 9, y: 21 } : { x: 12, y: 29 },
        },
      })
      overlays.push(marker)
      if (onPlaceClick) {
        listeners.push(maps.Event.addListener(marker, 'click', () => onPlaceClick(place.id)))
      }
      if (onPlaceMove) {
        listeners.push(maps.Event.addListener(marker, 'dragend', event =>
          onPlaceMove(place.id, event.coord.y, event.coord.x)))
      }
    })

    buildingPlaces.forEach((building) => {
      const position = new maps.LatLng(building.latitude, building.longitude)
      bounds.extend(position)
      const selected = building.id === selectedBuildingId
      const marker = new maps.Marker({
        position,
        map,
        zIndex: 10,
        title: `${building.name} · ${building.detail}`,
        icon: {
          content: `<div class="building-marker${selected ? ' selected' : ''}"><span>건</span><b>${escapeHtml(building.name)}</b></div>`,
          anchor: compactMarkers ? { x: 9, y: 17 } : { x: 12, y: 24 },
        },
      })
      overlays.push(marker)
      if (onBuildingClick) {
        listeners.push(maps.Event.addListener(marker, 'click', () => onBuildingClick(building.id)))
      }
    })

    const graphNodeById = new Map(graphNodes.map(node => [node.id, node]))
    graphEdges.forEach(edge => {
      const from = graphNodeById.get(edge.startNodeId)
      const to = graphNodeById.get(edge.endNodeId)
      if (!from || !to) return
      const selected = edge.id === selectedEdgeId
      const line = new maps.Polyline({
        map,
        path: [
          new maps.LatLng(from.latitude, from.longitude),
          new maps.LatLng(to.latitude, to.longitude),
        ],
        clickable: Boolean(onEdgeClick),
        strokeColor: selected ? '#335fda' : edge.indoor ? '#5b73b9' : '#8b948e',
        strokeWeight: selected ? 6 : onEdgeClick ? 4 : 2,
        strokeOpacity: selected ? 1 : 0.32,
        strokeStyle: selected || edge.indoor ? 'solid' : 'shortdash',
        zIndex: selected ? 5 : 2,
      })
      overlays.push(line)
      if (onEdgeClick) listeners.push(maps.Event.addListener(line, 'click', () => onEdgeClick(edge.id)))
    })

    const routeCoordinates = routePoints.map(point => new maps.LatLng(point.latitude, point.longitude))
    routeCoordinates.forEach(coordinate => bounds.extend(coordinate))

    if (routeCoordinates.length > 1) overlays.push(new maps.Polyline({
      map,
      path: routeCoordinates,
      strokeColor: '#ffffff',
      strokeWeight: 10,
      strokeOpacity: 0.9,
      strokeLineCap: 'round',
      strokeLineJoin: 'round',
    }))
    if (routeCoordinates.length > 1) overlays.push(new maps.Polyline({
      map,
      path: routeCoordinates,
      strokeColor: '#335fda',
      strokeWeight: 6,
      strokeOpacity: 1,
      strokeStyle: 'shortdash',
      strokeLineCap: 'round',
      strokeLineJoin: 'round',
    }))

    if (!preserveViewport) map.fitBounds(bounds, { top: 70, right: 70, bottom: 70, left: 70 })
    if (onMapClick) {
      listeners.push(maps.Event.addListener(map, 'click', event => onMapClick(event.coord.y, event.coord.x)))
    }

    return () => {
      listeners.forEach(listener => maps.Event.removeListener(listener))
      overlays.forEach((overlay) => overlay.setMap(null))
    }
  }, [
    places, start, end, routePoints, buildingPlaces, selectedBuildingId,
    graphNodes, graphEdges, selectedEdgeId, onEdgeClick, compactMarkers, preserveViewport,
    onMapClick, onPlaceClick, onPlaceMove, onBuildingClick,
  ])

  return (
    <>
      <div ref={containerRef} className="naver-map" />
      {loadError && (
        <div className="map-load-error">
          <strong>지도를 불러오지 못했습니다.</strong>
          <span>네이버 Cloud의 Web 서비스 URL에 http://localhost:5173을 등록했는지 확인해 주세요.</span>
        </div>
      )}
    </>
  )
}

export default NaverMap
