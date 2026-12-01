import { useEffect, useMemo, useRef, useState } from 'react'
import './App.css'
import NaverMap from './NaverMap'
import AdminMapEditor from './AdminMapEditor'
import { getBuildings, type Building } from './api/buildingApi'
import { saveRouteRecommendation, searchRoutes, type RouteResult } from './api/routeApi'

const quickPlaceNames = ['1캠퍼스 정문', '2캠퍼스 정문', '중앙도서관', '명신관']

function buildingFloors(building: Building) {
  const firstFloor = building.firstFloor ?? 1
  const basements = Array.from(
    { length: Math.max(0, building.basementFloorCount ?? 0) },
    (_, index) => -(building.basementFloorCount ?? 0) + index,
  )
  const aboveGround = Array.from(
    { length: Math.max(1, (building.floorCount ?? firstFloor) - firstFloor + 1) },
    (_, index) => index + firstFloor,
  )
  return [...basements, ...aboveGround]
}

function floorLabel(floor: number) {
  return floor < 0 ? `B${Math.abs(floor)}` : `${floor}층`
}

function isLandmarkInstruction(instruction: string) {
  return /정문|입구|후문|연결통로/.test(instruction)
}

function instructionContent(instruction: string, pathType: string) {
  if (pathType === 'ELEVATOR' || pathType === 'STAIRS') {
    return <span className="movement-text">{instruction}</span>
  }
  const connectionMatch = instruction.match(/^(.+)에서 (.+) 방향 연결통로를 이용하세요\.$/)
  if (connectionMatch) {
    return <><span className="place-name">{connectionMatch[1]}</span><span className="movement-text">에서</span><span className="place-name">{connectionMatch[2]}</span><span className="movement-text">방향</span><span className="connection-label">연결통로</span><span className="movement-text">를 이용하세요.</span></>
  }
  if (instruction.includes('연결통로')) {
    const [before, after] = instruction.split('연결통로', 2)
    return <><span className="movement-text">{before}</span><span className="connection-label">연결통로</span><span className="movement-text">{after}</span></>
  }
  const arrowParts = instruction.split(' → ')
  if (arrowParts.length === 2) {
    return <><span className="place-name">{arrowParts[0]}</span><span className="movement-text">→</span><span className="place-name">{arrowParts[1]}</span></>
  }
  const suffixes = [' 방향으로 이동하세요.', '(으)로 들어가세요.', '를 통해 들어가세요.']
  const suffix = suffixes.find(value => instruction.endsWith(value))
  if (!suffix) return <span className="movement-text">{instruction}</span>
  return <><span className="place-name">{instruction.slice(0, -suffix.length)}</span><span className="movement-text">{suffix}</span></>
}

export default function App() {
  if (window.location.pathname === '/admin/map-editor') return <EditorPage />
  return <RoutePage />
}

function EditorPage() {
  const [preview, setPreview] = useState(false)
  const [hasOpenedPreview, setHasOpenedPreview] = useState(false)
  return <>
    <nav className="admin-route-tabs" aria-label="편집 화면">
      <button type="button" aria-pressed={!preview} onClick={() => setPreview(false)}>지도 편집</button>
      <button type="button" aria-pressed={preview} onClick={() => { setHasOpenedPreview(true); setPreview(true) }}>경로 검토</button>
    </nav>
    <div hidden={preview}><AdminMapEditor /></div>
    <div hidden={!preview}>{hasOpenedPreview && <RoutePage preview />}</div>
  </>
}

function RoutePage({ preview = false }: { preview?: boolean }) {
  const [places, setPlaces] = useState<Building[]>([])
  const [start, setStart] = useState<number>()
  const [startFloor, setStartFloor] = useState(1)
  const [end, setEnd] = useState<number>()
  const [endFloor, setEndFloor] = useState(1)
  const [searched, setSearched] = useState<{ start: Building; end: Building; startFloor: number; endFloor: number }>()
  const [routes, setRoutes] = useState<RouteResult[]>([])
  const [selectedRoute, setSelectedRoute] = useState(0)
  const requestId = useRef(0)
  const route = routes[selectedRoute]
  const alternativeNumbers = new Map<string, number>()
  const [error, setError] = useState('')
  const [savingRecommendation, setSavingRecommendation] = useState(false)
  const [recommendationMessage, setRecommendationMessage] = useState('')
  const [showAllPins, setShowAllPins] = useState(true)
  const mapPlaces = useMemo(() => {
    if (showAllPins || !searched) return places
    return searched.start.id === searched.end.id ? [searched.start] : [searched.start, searched.end]
  }, [showAllPins, searched, places])

  useEffect(() => {
    const refreshBuildings = () => {
      getBuildings().then(values => {
        setPlaces(values)
        setStart(current => values.some(place => place.id === current) ? current : (values[1]?.id ?? values[0]?.id))
        setEnd(current => values.some(place => place.id === current) ? current : (values[2]?.id ?? values[1]?.id))
      }).catch(() => setError('백엔드에 연결할 수 없습니다. Spring Boot 실행 상태를 확인해 주세요.'))
    }
    const onVisibilityChange = () => { if (document.visibilityState === 'visible') refreshBuildings() }
    const onStorage = (event: StorageEvent) => {
      if (event.key === 'noongill-map-published-at') refreshBuildings()
    }
    refreshBuildings()
    window.addEventListener('focus', refreshBuildings)
    window.addEventListener('storage', onStorage)
    document.addEventListener('visibilitychange', onVisibilityChange)
    return () => {
      window.removeEventListener('focus', refreshBuildings)
      window.removeEventListener('storage', onStorage)
      document.removeEventListener('visibilitychange', onVisibilityChange)
    }
  }, [])
  const startPlace = useMemo(() => places.find(p => p.id === start), [places, start])
  const endPlace = useMemo(() => places.find(p => p.id === end), [places, end])
  const quickPlaces = useMemo(() => quickPlaceNames
    .map(name => places.find(place => place.name === name))
    .filter((place): place is Building => place !== undefined), [places])
  useEffect(() => {
    if (startPlace && !buildingFloors(startPlace).includes(startFloor)) setStartFloor(startPlace.firstFloor ?? 1)
  }, [startPlace, startFloor])
  useEffect(() => {
    if (endPlace && !buildingFloors(endPlace).includes(endFloor)) setEndFloor(endPlace.firstFloor ?? 1)
  }, [endPlace, endFloor])
  const findRoute = async () => {
    if (!startPlace || !endPlace) return
    setSearched({ start: startPlace, end: endPlace, startFloor, endFloor })
    setShowAllPins(false)
    const id = ++requestId.current
    setError('')
    setRecommendationMessage('')
    setRoutes([])
    setSelectedRoute(0)
    try {
      const results = await searchRoutes(startPlace.id, startFloor, endPlace.id, endFloor,
        ['FASTEST', 'RAIN_FREE'], true, preview)
      if (id === requestId.current) setRoutes(results)
    } catch {
      if (id === requestId.current) setError('이 조건으로 이동 가능한 경로가 없습니다.')
    }
  }
  const toggleRecommendation = async () => {
    if (!searched || !route?.recommendationId || savingRecommendation) return
    const id = requestId.current
    const { recommendationId } = route
    const recommended = !route.recommended
    setSavingRecommendation(true)
    setRecommendationMessage('')
    try {
      await saveRouteRecommendation(searched.start.id, searched.startFloor, searched.end.id, searched.endFloor,
        recommendationId, recommended)
      if (id === requestId.current) {
        setRoutes(current => current.map(item => item.recommendationId === recommendationId ? { ...item, recommended } : item))
        setRecommendationMessage(recommended ? '홈 추천 경로에 추가했습니다.' : '홈 추천 경로에서 제거했습니다.')
      }
    } catch {
      if (id === requestId.current) setRecommendationMessage('추천을 저장하지 못했습니다. 다시 검색해 주세요.')
    } finally {
      setSavingRecommendation(false)
    }
  }
  if (!startPlace || !endPlace) return <div className="loading-state">{error || '캠퍼스 데이터를 불러오는 중입니다…'}</div>

  return <div className="app-shell">
    <header className="topbar"><a className="brand" href="/"><span className="brand-mark"><img src="/noongill-path-logo.png" alt="눈길 로고" /></span><span><strong>눈길</strong><small>숙명여대 지름길</small></span></a>
      <nav><a className="active" href="#route">길찾기</a><a href="#places" onClick={()=>setShowAllPins(true)}>장소</a></nav></header>
    <main>
      <section className="route-panel" id="route"><div className="route-panel-heading"><div><span className="eyebrow">Sookmyung&apos;s Way</span><h1>어디로 갈까요?</h1></div></div>
        <div className="route-controls"><div className="place-fields">
          <label><span className="dot start-dot"/><span><small>출발</small><span className="location-selects">
            <select aria-label="출발 건물" value={start} onChange={e=>{const id=Number(e.target.value);setStart(id);setStartFloor(places.find(p=>p.id===id)?.firstFloor ?? 1)}}>{places.map(p=><option value={p.id} key={p.id}>{p.name}</option>)}</select>
            <select aria-label="출발 층" className="floor-select" value={startFloor} onChange={e=>setStartFloor(Number(e.target.value))}>{buildingFloors(startPlace).map(floor=><option value={floor} key={floor}>{floorLabel(floor)}</option>)}</select>
          </span></span></label>
          <div className="field-line"/><label><span className="dot end-dot"/><span><small>도착</small><span className="location-selects">
            <select aria-label="도착 건물" value={end} onChange={e=>{const id=Number(e.target.value);setEnd(id);setEndFloor(places.find(p=>p.id===id)?.firstFloor ?? 1)}}>{places.map(p=><option value={p.id} key={p.id}>{p.name}</option>)}</select>
            <select aria-label="도착 층" className="floor-select" value={endFloor} onChange={e=>setEndFloor(Number(e.target.value))}>{buildingFloors(endPlace).map(floor=><option value={floor} key={floor}>{floorLabel(floor)}</option>)}</select>
          </span></span></label>
          <button className="swap-button" onClick={()=>{setStart(end);setStartFloor(endFloor);setEnd(start);setEndFloor(startFloor)}}>⇅</button></div>
          <button className="search-button" onClick={()=>void findRoute()}>길 찾기</button></div>
      </section>
      <section className="workspace"><div className="map-card"><div className="map-toolbar"><b>숙명여대 캠퍼스</b></div>
        <div className="campus-map"><NaverMap
          places={mapPlaces}
          start={searched?.start} end={searched?.end} routePoints={route?.points}/>
          <div className="map-legend"><span><i className="indoor"/> 선택한 경로</span></div></div></div>
        <aside className="result-card"><div className="result-header"><div>
          {searched
            ? <h2>{searched.start.name} {floorLabel(searched.startFloor)} <span>→</span> {searched.end.name} {floorLabel(searched.endFloor)}</h2>
            : <h2>출발·도착을 선택한 뒤 길 찾기를 눌러주세요.</h2>}
          {route && <div className="route-option-row"><select className="route-option-select" aria-label="추천 경로" value={selectedRoute}
            onChange={event => setSelectedRoute(Number(event.target.value))}>
            {routes.map((option, index) => <option value={index} key={index}>
              {option.recommendationId
                ? `${preview ? '' : '추천 · '}${option.routeType === 'DEFAULT' ? '기본 경로 대체' : option.routeType === 'RAIN_FREE' ? '실내 우선 대체' : '빠른 경로 대체'} ${(() => { const number = (alternativeNumbers.get(option.routeType) ?? 0) + 1; alternativeNumbers.set(option.routeType, number); return number })()}${preview && option.recommended ? ' ★' : ''}`
                : option.routeType === 'DEFAULT' ? '기본 경로'
                : option.routeType === 'RAIN_FREE' ? '실내 우선'
                : '빠른 경로'}
            </option>)}
          </select>
            {preview && route.recommendationId && <button type="button" className="route-recommendation"
              aria-pressed={Boolean(route.recommended)} disabled={savingRecommendation}
              onClick={() => void toggleRecommendation()}>
              {route.recommended ? '★ 추천 해제' : '☆ 홈에 추천'}
            </button>}
            <div className="route-summary">
              <strong>약 {Math.max(1, Math.ceil(route.estimatedSeconds / 60))}분</strong>
              <span>{Math.round(route.totalDistanceMeters)}m</span>
              <span>실내 {Math.round(route.indoorRatio * 100)}%</span>
            </div>
          </div>}
        </div></div>
          {error && <p className="route-error">{error}</p>}
          {recommendationMessage && <p className="field-help" role="status">{recommendationMessage}</p>}
          {route && searched && <>
            <ol className="segment-list">{route.segments.map((s,i)=><li className={`${isLandmarkInstruction(s.instruction) ? 'landmark-step' : ''} ${s.pathType === 'ELEVATOR' || s.pathType === 'STAIRS' ? 'vertical-step' : ''}`} key={`${s.edgeId}-${i}`}><i>{i+1}</i><div className="segment-content"><strong>{instructionContent(s.instruction, s.pathType)}</strong></div></li>)}</ol>
            <p className="arrival-message">{searched.end.name} {floorLabel(searched.endFloor)}에 도착했습니다.</p></>}
        </aside></section>
      <section className="quick-places" id="places"><div><span className="eyebrow">QUICK ACCESS</span><h2>자주 찾는 장소</h2></div><div className="place-chips">{quickPlaces.map(p=><button onClick={()=>{setEnd(p.id);setEndFloor(p.firstFloor ?? 1)}} key={p.id}><span>{p.name[0]}</span><b>{p.name}</b><small>{p.detail}</small></button>)}</div></section>
    </main><footer><strong>눈길</strong><span>네이버 지도는 배경과 경로 시각화에만 사용합니다.</span><small>실제 통행 가능 여부를 확인해 주세요.</small></footer>
  </div>
}
