import axios from 'axios'

export type RouteType = 'FASTEST' | 'RAIN_FREE' | 'ACCESSIBLE'
export type RoutePoint = {
  nodeId: number; name: string; latitude: number; longitude: number
  floor: number | null; buildingId: number | null; nodeType: string
}
export type RouteSegment = {
  edgeId: number; fromNodeId: number; toNodeId: number; instruction: string
  distanceMeters: number; estimatedSeconds: number; pathType: string; indoor: boolean
}
export type RouteResult = {
  routeType: RouteType | 'DEFAULT'; totalDistanceMeters: number; estimatedSeconds: number
  indoorRatio: number; points: RoutePoint[]; segments: RouteSegment[]
  recommendationId?: string | null; recommended?: boolean
}

function buildingPair(startBuildingId: number, startFloor: number, destinationBuildingId: number, destinationFloor: number) {
  return {
    start: { type: 'BUILDING', buildingId: startBuildingId, floor: startFloor },
    destination: { type: 'BUILDING', buildingId: destinationBuildingId, floor: destinationFloor },
  }
}

export async function searchRoutes(
  startBuildingId: number,
  startFloor: number,
  destinationBuildingId: number,
  destinationFloor: number,
  routeTypes: RouteType[],
  ranked = false,
  preview = false,
) {
  return (await axios.post<RouteResult[]>(preview ? '/api/admin/routes/search' : '/api/routes/search', {
    ...buildingPair(startBuildingId, startFloor, destinationBuildingId, destinationFloor),
    routeTypes,
  }, { params: { ranked } })).data
}

export async function saveRouteRecommendation(
  startBuildingId: number, startFloor: number, destinationBuildingId: number, destinationFloor: number,
  recommendationId: string, recommended: boolean,
) {
  await axios.put('/api/admin/routes/recommendation', {
    search: { ...buildingPair(startBuildingId, startFloor, destinationBuildingId, destinationFloor), routeTypes: ['FASTEST', 'RAIN_FREE'] },
    recommendationId,
    recommended,
  })
}
