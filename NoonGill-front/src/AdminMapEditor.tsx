import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import NaverMap from './NaverMap'
import {
  deleteBuildingById, getMapData, publishMap, type MapData, type MapEdge, type MapNode,
} from './api/adminMapApi'

type Mode = 'SELECT' | 'ADD_BUILDING' | 'ADD_NODE' | 'ADD_EDGE' | 'DELETE'
const modeLabels: Record<Mode, string> = {
  SELECT: '선택·수정', ADD_BUILDING: '건물 추가', ADD_NODE: '구역·지점 추가',
  ADD_EDGE: '연결하기', DELETE: '지점 삭제',
}
type FloorFilter = { building: string; floor: string }
const allFloors: FloorFilter = { building: '', floor: '' }
const floorName = (floor: number | null) => floor == null ? '층 미지정' : floor < 0 ? `B${-floor}` : `${floor}층`
const buildingMatches = (node: MapNode, building: string) =>
  building === '' || (building === 'outside' ? node.buildingId == null : String(node.buildingId) === building)
const floorMatches = (node: MapNode, filter: FloorFilter) => buildingMatches(node, filter.building)
  && (filter.floor === '' || String(node.floor ?? 'none') === filter.floor)

function FloorPicker({ data, value, onChange, label }: {
  data: MapData; value: FloorFilter; onChange: (value: FloorFilter) => void; label: string
}) {
  const building = data.buildings.find(item => String(item.id) === value.building)
  const firstFloor = building?.firstFloor ?? 1
  const floors = new Set<number>()
  for (let floor = -(building?.basementFloorCount ?? 0); floor <= (building?.floorCount ?? 0); floor++) {
    if (floor < 0 || floor >= firstFloor) floors.add(floor)
  }
  for (const node of data.nodes) {
    if (!node.virtualNode && node.floor != null && buildingMatches(node, value.building)
      && (firstFloor === 1 || (node.floor >= firstFloor && node.floor <= (building?.floorCount ?? 0)))) floors.add(node.floor)
  }
  return <div className="admin-floor-picker">
    <label>{label} 건물<select value={value.building}
      onChange={event => onChange({ building: event.target.value, floor: '' })}>
      <option value="">전체 건물</option><option value="outside">외부</option>
      {data.buildings.map(item => <option value={item.id} key={item.id}>{item.name}</option>)}
    </select></label>
    <label>{label} 층<select value={value.floor}
      onChange={event => onChange({ ...value, floor: event.target.value })}>
      <option value="">전체 층</option><option value="none">층 미지정</option>
      {[...floors].sort((a, b) => a - b).map(floor => <option value={floor} key={floor}>{floorName(floor)}</option>)}
    </select></label>
  </div>
}

export default function AdminMapEditor() {
  const [data, setData] = useState<MapData>({ buildings: [], nodes: [], edges: [] })
  const [mode, setMode] = useState<Mode>('SELECT')
  const [selected, setSelected] = useState<number[]>([])
  const selectedRef = useRef<number[]>([])
  const nodePropertiesRef = useRef<HTMLDivElement>(null)
  const edgePropertiesRef = useRef<HTMLDivElement>(null)
  const [selectedBuildingId, setSelectedBuildingId] = useState<number>()
  const [selectedEdgeId, setSelectedEdgeId] = useState<number>()
  const [view, setView] = useState<FloorFilter>(allFloors)
  const [targetView, setTargetView] = useState<FloorFilter>(allFloors)
  const [targetId, setTargetId] = useState('')
  const [focusPoint, setFocusPoint] = useState<{ latitude: number; longitude: number }>()
  const [deletedBuildingIds, setDeletedBuildingIds] = useState<number[]>([])
  const [deletedNodeIds, setDeletedNodeIds] = useState<number[]>([])
  const [deletedEdgeIds, setDeletedEdgeIds] = useState<number[]>([])
  const [message, setMessage] = useState('건물을 등록하고, 지도에 구역 또는 출입구를 찍은 뒤 연결하세요.')
  const [saving, setSaving] = useState(false)
  useEffect(() => { selectedRef.current = selected }, [selected])
  const modeRef = useRef<Mode>(mode)
  const dataRef = useRef<MapData>(data)
  useEffect(() => { modeRef.current = mode }, [mode])
  useEffect(() => { dataRef.current = data }, [data])

  useEffect(() => { getMapData().then(setData).catch(() => setMessage('서버에서 지도 데이터를 불러오지 못했습니다.')) }, [])
  const nodesById = useMemo(() => new Map(data.nodes.map(node => [node.id, node])), [data.nodes])
  const visibleNodes = useMemo(() => data.nodes.filter(node => !node.virtualNode && floorMatches(node, view)), [data.nodes, view])
  const visibleNodeIds = useMemo(() => new Set(visibleNodes.map(node => node.id)), [visibleNodes])
  const visibleEdges = useMemo(() => data.edges.filter(edge =>
    visibleNodeIds.has(edge.startNodeId) && visibleNodeIds.has(edge.endNodeId)), [data.edges, visibleNodeIds])
  const listedEdges = data.edges.filter(edge => visibleNodeIds.has(edge.startNodeId) || visibleNodeIds.has(edge.endNodeId))
  const targetNodes = data.nodes.filter(node => !node.virtualNode && node.id !== selected[0] && floorMatches(node, targetView))
  const describeNode = (node?: MapNode) => {
    if (!node) return '지점 없음'
    const building = data.buildings.find(item => item.id === node.buildingId)
    return `${building?.name ?? '외부'} · ${floorName(node.floor)} · ${node.name}`
  }
  const mapPlaces = useMemo(() => visibleNodes.map(node => ({
    id: node.id, name: node.name, detail: floorName(node.floor),
    latitude: node.latitude, longitude: node.longitude,
  })), [visibleNodes])
  const buildingPlaces = useMemo(() => data.buildings.map(building => ({
    id: building.id, name: building.name, detail: building.detail,
    latitude: building.latitude, longitude: building.longitude,
  })), [data.buildings])
  const fallback = mapPlaces.find(place => place.id === selected[0])
    ?? { id: 0, name: '숙명여대', detail: '', latitude: 37.54525, longitude: 126.96455 }
  const showNode = (node: MapNode) => {
    setView({ building: String(node.buildingId ?? 'outside'), floor: String(node.floor ?? 'none') })
    setFocusPoint({ latitude: node.latitude, longitude: node.longitude })
  }

  const addNode = useCallback((latitude: number, longitude: number) => {
    if (modeRef.current === 'ADD_BUILDING') {
      const id = -Date.now()
      setData(value => ({ ...value, buildings: [...value.buildings, {
        id, name: '새 건물', detail: '건물 설명', latitude, longitude,
        floorCount: 0, basementFloorCount: 0,
      }] }))
      setSelectedBuildingId(id)
      setSelectedEdgeId(undefined)
      setSelected([])
      setMessage('새 건물이 추가되었습니다. 오른쪽에서 이름과 설명을 수정하세요.')
      return
    }
    if (modeRef.current !== 'ADD_NODE') return
    const id = -Date.now()
    const buildingId = dataRef.current.buildings.find(item => String(item.id) === view.building)?.id ?? null
    const floor = view.floor && view.floor !== 'none' ? Number(view.floor) : null
    const node: MapNode = { id, name: '새 보행 구역', latitude, longitude, floor, nodeType: 'LOBBY',
      buildingId, indoorX: null, indoorY: null, virtualNode: false }
    setData(value => ({ ...value, nodes: [...value.nodes, node] }))
    setSelectedBuildingId(undefined)
    setSelectedEdgeId(undefined)
    setSelected([id]); setMessage('새 노드가 추가되었습니다. 오른쪽에서 속성을 수정하세요.')
  }, [view])

  const createEdge = useCallback((startNodeId: number, endNodeId: number) => {
    if (startNodeId === endNodeId) {
      setMessage('같은 노드는 서로 연결할 수 없습니다.')
      return false
    }
    const currentData = dataRef.current
    const a = currentData.nodes.find(node => node.id === startNodeId)
    const b = currentData.nodes.find(node => node.id === endNodeId)
    if (!a || !b) {
      setMessage('입력한 ID에 해당하는 노드를 찾을 수 없습니다.')
      return false
    }
    const alreadyExists = currentData.edges.some(edge =>
      (edge.startNodeId === startNodeId && edge.endNodeId === endNodeId)
      || (edge.startNodeId === endNodeId && edge.endNodeId === startNodeId))
    if (alreadyExists) {
      selectedRef.current = []
      setSelected([])
      setMessage('두 노드 사이에 이미 Edge가 있습니다.')
      return false
    }
    const distance = haversine(a.latitude, a.longitude, b.latitude, b.longitude)
    const sameBuilding = a.buildingId != null && a.buildingId === b.buildingId
    const connectingBuildings = a.buildingId != null && b.buildingId != null && !sameBuilding
      && a.nodeType === 'CONNECTOR' && b.nodeType === 'CONNECTOR'
    const edge: MapEdge = {
      id: -Date.now(), startNodeId: a.id, endNodeId: b.id,
      pathType: connectingBuildings ? 'BUILDING_CONNECTION' : sameBuilding ? 'CORRIDOR' : 'OUTDOOR',
      distanceMeters: Math.round(distance), durationSeconds: Math.round(distance * 1.5),
      indoor: sameBuilding || connectingBuildings, rainExposure: sameBuilding || connectingBuildings ? 0 : 1,
      stairCount: 0, wheelchairAccessible: true, bidirectional: true,
      connectionFloors: [], customDuration: false,
    }
    setData(current => ({ ...current, edges: [...current.edges, edge] }))
    selectedRef.current = []
    setSelected([])
    setSelectedEdgeId(edge.id)
    setMessage(`${a.name} ↔ ${b.name} Edge를 만들었습니다.${sameBuilding ? ' 같은 건물이므로 실내로 설정했습니다.' : ''}`)
    return true
  }, [])

  const selectNode = useCallback((id: number) => {
    setSelectedBuildingId(undefined)
    setSelectedEdgeId(undefined)
    if (modeRef.current === 'DELETE') {
      const connectedEdgeIds = dataRef.current.edges
        .filter(edge => edge.startNodeId === id || edge.endNodeId === id)
        .map(edge => edge.id)
      setData(value => ({ ...value, nodes: value.nodes.filter(node => node.id !== id),
        edges: value.edges.filter(edge => edge.startNodeId !== id && edge.endNodeId !== id) }))
      if (id > 0) setDeletedNodeIds(value => [...value, id])
      setDeletedEdgeIds(value => [
        ...value,
        ...connectedEdgeIds.filter(edgeId => edgeId > 0 && !value.includes(edgeId)),
      ])
      setSelected([]); return
    }
    if (modeRef.current === 'ADD_EDGE') {
      const currentSelection = selectedRef.current
      if (currentSelection.length !== 1) {
        selectedRef.current = [id]
        setSelected([id])
        setTargetId('')
        setTargetView(allFloors)
        setMessage('연결할 두 번째 노드를 선택하세요.')
        return
      }
      const startNodeId = currentSelection[0]
      createEdge(startNodeId, id)
      return
    }
    setSelected([id])
  }, [createEdge])
  const selectBuilding = useCallback((id: number) => {
    if (modeRef.current === 'ADD_EDGE') {
      setMessage('Edge를 만들 때는 원형 Node 마커를 선택하세요.')
      return
    }
    setSelectedBuildingId(id)
    setSelectedEdgeId(undefined)
    setSelected([])
  }, [])
  const moveNode = useCallback((id: number, latitude: number, longitude: number) => {
    setData(current => {
      const nodes = current.nodes.map(node =>
        node.id === id ? { ...node, latitude, longitude } : node)
      const nodeById = new Map(nodes.map(node => [node.id, node]))
      const edges = current.edges.map(edge => {
        if (edge.startNodeId !== id && edge.endNodeId !== id) return edge
        const startNode = nodeById.get(edge.startNodeId)
        const endNode = nodeById.get(edge.endNodeId)
        if (!startNode || !endNode) return edge
        const distanceMeters = Math.round(haversine(
          startNode.latitude, startNode.longitude,
          endNode.latitude, endNode.longitude,
        ))
        return {
          ...edge,
          distanceMeters,
          durationSeconds: edge.customDuration ? edge.durationSeconds : Math.round(distanceMeters * 1.5),
        }
      })
      return { ...current, nodes, edges }
    })
    setSelectedBuildingId(undefined)
    setSelectedEdgeId(undefined)
    setSelected([id])
    setMessage(`Node ${id}의 위치와 연결된 Edge의 거리·예상 시간을 다시 계산했습니다.`)
  }, [])

  const selectedNode = data.nodes.find(node => node.id === selected[0])
  const selectedNodeId = selectedNode?.id
  useEffect(() => {
    if (mode === 'SELECT' && selectedNodeId != null) {
      nodePropertiesRef.current?.scrollIntoView({ block: 'nearest' })
    }
  }, [mode, selectedNodeId])
  const verticalBuilding = data.buildings.find(building => building.id === selectedNode?.buildingId)
  const verticalFirstFloor = verticalBuilding?.firstFloor ?? 1
  const verticalFloors = verticalBuilding ? [
    ...Array.from({ length: verticalBuilding.basementFloorCount ?? 0 }, (_, i) => i - verticalBuilding.basementFloorCount),
    ...Array.from({ length: Math.max(0, verticalBuilding.floorCount - verticalFirstFloor + 1) }, (_, i) => i + verticalFirstFloor),
  ] : []
  const selectedBuilding = data.buildings.find(building => building.id === selectedBuildingId)
  const selectedEdge = data.edges.find(edge => edge.id === selectedEdgeId)
  const selectEdge = useCallback((id: number) => {
    selectedRef.current = []
    setSelected([])
    setSelectedBuildingId(undefined)
    setSelectedEdgeId(id)
  }, [])
  useEffect(() => {
    if (selectedEdgeId != null) edgePropertiesRef.current?.scrollIntoView({ block: 'nearest' })
  }, [selectedEdgeId])
  const selectedEdgeStart = selectedEdge
    ? data.nodes.find(node => node.id === selectedEdge.startNodeId) : undefined
  const selectedEdgeEnd = selectedEdge
    ? data.nodes.find(node => node.id === selectedEdge.endNodeId) : undefined
  const updateNode = (patch: Partial<MapNode>) => {
    if (!selectedNode) return
    setData(value => ({ ...value, nodes: value.nodes.map(node => node.id === selectedNode.id ? { ...node, ...patch } : node) }))
  }
  const updateBuilding = (patch: Partial<MapData['buildings'][number]>) => {
    if (!selectedBuilding) return
    setData(value => ({ ...value, buildings: value.buildings.map(building =>
      building.id === selectedBuilding.id ? { ...building, ...patch } : building) }))
  }
  const updateEdge = (patch: Partial<MapEdge>) => {
    if (!selectedEdge) return
    setData(value => ({ ...value, edges: value.edges.map(edge =>
      edge.id === selectedEdge.id ? { ...edge, ...patch } : edge) }))
  }
  const save = async () => {
    if (saving) return
    setSaving(true)
    setMessage('Node·Edge를 PostgreSQL에 저장하는 중입니다…')
    try {
      await publishMap({
        buildings: data.buildings, nodes: data.nodes, edges: data.edges,
        deletedBuildingIds, deletedNodeIds, deletedEdgeIds,
      })
      const fresh = await getMapData()
      setData(fresh)
      if (Number(view.building) < 0) setView(allFloors)
      setDeletedNodeIds([])
      setDeletedEdgeIds([])
      setDeletedBuildingIds([])
      setSelected([])
      setSelectedEdgeId(current => fresh.edges.some(edge => edge.id === current) ? current : undefined)
      selectedRef.current = []
      setMessage('저장 완료: DB 저장과 경로 그래프 재적용이 완료되었습니다.')
      localStorage.setItem('noongill-map-published-at', String(Date.now()))
    } catch {
      setMessage('저장 실패: Spring Boot가 8080 포트에서 실행 중인지 확인해 주세요.')
    } finally {
      setSaving(false)
    }
  }
  const deleteBuilding = async (id: number, name: string) => {
    if (!window.confirm(`'${name}' 건물을 삭제할까요?\n연결된 노드는 유지되며 건물 연결만 해제됩니다.`)) return
    if (id > 0) {
      try {
        await deleteBuildingById(id)
      } catch {
        setMessage('건물 삭제에 실패했습니다. Spring Boot 실행 상태를 확인해 주세요.')
        return
      }
    }
    setData(value => ({
      ...value,
      buildings: value.buildings.filter(building => building.id !== id),
      nodes: value.nodes.map(node => node.buildingId === id ? { ...node, buildingId: null } : node),
    }))
    if (selectedBuildingId === id) setSelectedBuildingId(undefined)
    if (view.building === String(id)) setView(allFloors)
    if (targetView.building === String(id)) {
      setTargetView(allFloors)
      setTargetId('')
    }
    localStorage.setItem('noongill-map-published-at', String(Date.now()))
    setMessage(`${name} 건물을 DB에서 삭제했습니다.`)
  }

  return <div className="admin-page">
    <header className="admin-header"><div><b>눈길 지도 편집기</b><span>건물 · 보행 구역 · 이동 연결</span></div>
      <a href="/">사용자 지도 보기</a></header>
    <div className="admin-toolbar">
      {(['SELECT','ADD_BUILDING','ADD_NODE','ADD_EDGE','DELETE'] as Mode[]).map(value =>
        <button className={mode === value ? 'active' : ''} onClick={() => {
          modeRef.current = value
          selectedRef.current = []
          setMode(value)
          setSelected([])
          setSelectedEdgeId(undefined)
        }} key={value}>{modeLabels[value]}</button>)}
      <button className="publish-button" disabled={saving} onClick={() => void save()}>
        {saving ? '저장 중…' : '저장하고 게시'}
      </button>
    </div>
    <section className="admin-map-filter" aria-label="지도 표시 범위">
      <FloorPicker data={data} value={view} onChange={setView} label="표시할" />
    </section>
    <main className="admin-workspace">
      <section className="admin-map"><NaverMap places={mapPlaces} start={fallback} end={fallback}
        buildingPlaces={buildingPlaces} selectedBuildingId={selectedBuildingId}
        graphNodes={visibleNodes} graphEdges={visibleEdges} selectedEdgeId={selectedEdgeId}
        onEdgeClick={mode === 'SELECT' ? selectEdge : undefined}
        compactMarkers preserveViewport focusPoint={focusPoint}
        onMapClick={addNode} onPlaceClick={selectNode}
        onPlaceMove={mode === 'ADD_EDGE' ? undefined : moveNode}
        onBuildingClick={selectBuilding} /></section>
      <aside className="admin-panel">
        <p className="admin-message">{message}</p>
        {mode === 'ADD_EDGE' && <div className="property-form admin-connect">
          {!selectedNode ? <p className="field-help">지도 또는 지점 목록에서 연결 시작점을 선택하세요.</p> : <>
            <h3>시작점</h3>
            <span>{describeNode(selectedNode)}</span>
            <button type="button" onClick={() => { selectedRef.current = []; setSelected([]) }}>시작점 다시 선택</button>
            <FloorPicker data={data} value={targetView} label="연결할"
              onChange={value => { setTargetView(value); setTargetId('') }} />
            <label>연결할 지점<select value={targetId} onChange={event => setTargetId(event.target.value)}>
              <option value="">지점 선택</option>
              {targetNodes.map(node => <option value={node.id} key={node.id}>{describeNode(node)}</option>)}
            </select></label>
            <div className="admin-node-actions">
              <button type="button" disabled={!targetId} onClick={() => {
                const target = nodesById.get(Number(targetId))
                if (target) showNode(target)
              }}>대상 위치 보기</button>
              <button type="button" disabled={!targetId}
                onClick={() => createEdge(selectedNode.id, Number(targetId))}>연결 추가</button>
            </div>
          </>}
        </div>}
        {selectedEdge ? <div className="property-form edge-property-form" ref={edgePropertiesRef}>
          <h3>엣지 정보</h3>
          <div className="admin-node-actions">
            {selectedEdgeStart && <button type="button" onClick={() => showNode(selectedEdgeStart)}>
              출발 · {describeNode(selectedEdgeStart)}
            </button>}
            {selectedEdgeEnd && <button type="button" onClick={() => showNode(selectedEdgeEnd)}>
              도착 · {describeNode(selectedEdgeEnd)}
            </button>}
          </div>
          <label>이동 구간 유형<select value={selectedEdge.pathType}
            onChange={e => updateEdge({ pathType: e.target.value })}>
            {[
              ['OUTDOOR', '야외 길'],
              ['ENTRANCE', '출입구'],
              ['CORRIDOR', '실내 복도'],
              ['STAIRS', '계단'],
              ['ELEVATOR', '엘리베이터'],
              ['COVERED_PATH', '지붕 있는 길'],
              ['BUILDING_CONNECTION', '건물 연결통로'],
            ].map(([value, label]) => <option value={value} key={value}>{label} ({value})</option>)}
          </select></label>
          <div className="edge-number-grid">
            <label>거리(m)<input type="number" min="0" step="1" value={selectedEdge.distanceMeters}
              onChange={e => updateEdge({ distanceMeters: Number(e.target.value) })}/></label>
            <label>예상 시간(초)<input type="number" min="0" step="any"
              value={selectedEdge.customDuration || selectedEdge.pathType === 'STAIRS' || selectedEdge.pathType === 'ELEVATOR'
                ? selectedEdge.durationSeconds : Math.round(selectedEdge.distanceMeters * 15) / 10}
              onChange={e => updateEdge({ durationSeconds: Number(e.target.value), customDuration: true })}/></label>
            <label>비 노출도(0~1)<input type="number" min="0" max="1" step="0.1" value={selectedEdge.rainExposure}
              onChange={e => updateEdge({ rainExposure: Number(e.target.value) })}/></label>
            <label>계단 수<input type="number" min="0" step="1" value={selectedEdge.stairCount}
              onChange={e => updateEdge({ stairCount: Number(e.target.value) })}/></label>
          </div>
          <label className="check-field"><input type="checkbox" checked={selectedEdge.indoor}
            onChange={e => updateEdge({ indoor: e.target.checked })}/> 실내 구간</label>
          <label className="check-field"><input type="checkbox" checked={selectedEdge.wheelchairAccessible}
            onChange={e => updateEdge({ wheelchairAccessible: e.target.checked })}/> 휠체어 통행 가능</label>
          <label className="check-field"><input type="checkbox" checked={selectedEdge.bidirectional}
            onChange={e => updateEdge({ bidirectional: e.target.checked })}/> 양방향 통행</label>
          {selectedEdge.customDuration && <button type="button" onClick={() => updateEdge({
            customDuration: false, durationSeconds: selectedEdge.distanceMeters * 1.5,
          })}>기본 시간으로 되돌리기</button>}
        </div> : selectedBuilding ? <div className="property-form">
          <h3>건물 속성</h3>
          <label>건물명<input value={selectedBuilding.name}
            onChange={e => updateBuilding({ name: e.target.value })}/></label>
          <label>설명<input value={selectedBuilding.detail}
            onChange={e => updateBuilding({ detail: e.target.value })}/></label>
          {(selectedBuilding.firstFloor ?? 1) > 1 ? <small>{selectedBuilding.firstFloor}~{selectedBuilding.floorCount}층</small> : <>
          <label>지상 층수 (0 = 미등록)<input type="number" min="0" value={selectedBuilding.floorCount}
            onChange={e => updateBuilding({ floorCount: Math.max(0, Number(e.target.value) || 0) })}/></label>
          <label>지하 층수<input type="number" min="0" value={selectedBuilding.basementFloorCount ?? 0}
            onChange={e => updateBuilding({ basementFloorCount: Math.max(0, Number(e.target.value) || 0) })}/></label>
          </>}
          <small>{selectedBuilding.latitude.toFixed(7)}, {selectedBuilding.longitude.toFixed(7)}</small>
        </div> : selectedNode && mode !== 'ADD_EDGE' ? <div className="property-form" ref={nodePropertiesRef}>
          <h3>노드 정보</h3>
          <small>{describeNode(selectedNode)} · ID {selectedNode.id > 0 ? selectedNode.id : '저장 전'}</small>
          <label>이름<input value={selectedNode.name} onChange={e => updateNode({ name: e.target.value })}/></label>
          <label>유형<select value={selectedNode.nodeType} onChange={e => updateNode({ nodeType: e.target.value })}>
            {[
              ['OUTDOOR', '외부'],
              ['ENTRANCE', '정문·출입구'],
              ['DOOR', '문'],
              ['LOBBY', '보행 구역 / 로비'],
              ['CORRIDOR', '복도'],
              ['STAIRS', '계단'],
              ['ELEVATOR', '엘리베이터'],
              ['CONNECTOR', '연결통로'],
              ['WAYPOINT', '길안내'],
            ].map(([value, label]) => <option value={value} key={value}>{label} ({value})</option>)}</select></label>
          <label>건물<select value={selectedNode.buildingId ?? ''} onChange={e => updateNode({
            buildingId: e.target.value ? Number(e.target.value) : null, servedFromFloor: null, servedToFloor: null,
          })}>
            <option value="">없음</option>{data.buildings.map(b => <option value={b.id} key={b.id}>{b.name}</option>)}</select></label>
          {verticalFirstFloor > 1 ? <label>층<select value={selectedNode.floor ?? ''}
            onChange={e => updateNode({ floor: e.target.value ? Number(e.target.value) : null })}>
            <option value="">층 미지정</option>
            {selectedNode.floor != null && !verticalFloors.includes(selectedNode.floor) &&
              <option value={selectedNode.floor} disabled>{floorName(selectedNode.floor)} (기존 값)</option>}
            {verticalFloors.map(floor => <option key={floor} value={floor}>{floorName(floor)}</option>)}
          </select></label> : <label>층<input type="number" value={selectedNode.floor ?? ''} onChange={e => updateNode({ floor: e.target.value ? Number(e.target.value) : null })}/></label>}
          {(selectedNode.nodeType === 'STAIRS' || selectedNode.nodeType === 'ELEVATOR') && <>
            <div className="edge-number-grid">
              <label>이동 시작층<select value={selectedNode.servedFromFloor ?? ''} disabled={!verticalFloors.length}
                onChange={e => updateNode({ servedFromFloor: e.target.value === '' ? null : Number(e.target.value) })}>
                <option value="">건물 최저층</option>
                {verticalFloors.map(floor => <option key={floor} value={floor}>{floorName(floor)}</option>)}
              </select></label>
              <label>이동 끝층<select value={selectedNode.servedToFloor ?? ''} disabled={!verticalFloors.length}
                onChange={e => updateNode({ servedToFloor: e.target.value === '' ? null : Number(e.target.value) })}>
                <option value="">건물 최고층</option>
                {verticalFloors.map(floor => <option key={floor} value={floor}>{floorName(floor)}</option>)}
              </select></label>
            </div>
            <p className="field-help">{verticalFloors.length
              ? '이동 범위를 따로 지정하지 않으면 건물 전체 층을 연결합니다.'
              : '이동 범위를 설정하려면 건물을 지정하고 건물의 층수를 등록하세요.'}</p>
          </>}
          <small>{selectedNode.latitude.toFixed(7)}, {selectedNode.longitude.toFixed(7)}</small>
        </div> : mode === 'SELECT' ? <p className="field-help">지도에서 노드 핀이나 연결선을 누르면 속성을 수정할 수 있습니다.</p> : null}
        <h3>표시 중인 지점 {visibleNodes.length}개</h3>
        <div className="admin-node-list">{visibleNodes.map(node =>
          <button type="button" aria-pressed={selected.includes(node.id)} key={node.id}
            onClick={() => selectNode(node.id)}>{describeNode(node)}</button>)}</div>
        <h3>건물 {data.buildings.length}개</h3>
        <div className="building-list">{data.buildings.map(building =>
          <div className={selectedBuildingId === building.id ? 'active' : ''} key={building.id}>
            <button className="building-select" onClick={() => { setSelectedBuildingId(building.id); setSelected([]) }}>
              <b>{building.name}</b><small>{building.detail}</small>
            </button>
            <button className="building-delete" aria-label={`${building.name} 삭제`}
              onClick={() => void deleteBuilding(building.id, building.name)}>삭제</button>
          </div>)}</div>
        <h3>현재 범위의 연결 {listedEdges.length}개</h3>
        <div className="edge-list">{listedEdges.map(edge => <div
          className={selectedEdgeId === edge.id ? 'active' : ''} key={edge.id}>
          <button type="button" className="edge-select" onClick={() => {
            const start = nodesById.get(edge.startNodeId)
            const end = nodesById.get(edge.endNodeId)
            const anchor = visibleNodeIds.has(edge.startNodeId) ? start : end
            if (anchor) showNode(anchor)
            selectEdge(edge.id)
          }}>{describeNode(nodesById.get(edge.startNodeId))} {edge.bidirectional ? '↔' : '→'} {describeNode(nodesById.get(edge.endNodeId))}</button>
          <b>{edge.pathType} · {Math.round(edge.distanceMeters)}m</b>
          <button onClick={event => {
            event.stopPropagation()
            setData(v => ({...v, edges: v.edges.filter(e => e.id !== edge.id)}))
            if(edge.id > 0) setDeletedEdgeIds(v => [...v, edge.id])
            if (selectedEdgeId === edge.id) setSelectedEdgeId(undefined)
          }}>삭제</button>
        </div>)}</div>
      </aside>
    </main>
  </div>
}

function haversine(lat1: number, lon1: number, lat2: number, lon2: number) {
  const p = Math.PI / 180
  const a = .5 - Math.cos((lat2-lat1)*p)/2 + Math.cos(lat1*p)*Math.cos(lat2*p)*(1-Math.cos((lon2-lon1)*p))/2
  return 12742000 * Math.asin(Math.sqrt(a))
}
