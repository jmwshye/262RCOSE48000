import {
  BadRequestException,
  Body,
  Controller,
  Get,
  Header,
  NotFoundException,
  Param,
  Put,
  Query,
  Req,
  UseGuards,
} from '@nestjs/common';
import { z } from 'zod';
import { AuthGuard, type AuthenticatedRequest } from '../auth/auth.guard.js';
import { WeatherService } from './weather.service.js';
import {
  calibrationSchema,
  incidentPressureSchema,
  rangeSchema,
} from './weather.schemas.js';

function id(value: string) {
  if (!z.uuid().safeParse(value).success) throw new NotFoundException();
  return value;
}
function input<S extends z.ZodType>(schema: S, body: unknown): z.output<S> {
  const result = schema.safeParse(body);
  if (!result.success) throw new BadRequestException();
  return result.data;
}

/** 기압 높이 추정(시험 중). 출근·호출 요청과 따로 받는다. API.md `기압 높이 추정` */
@Controller()
@UseGuards(AuthGuard)
export class WeatherController {
  constructor(private readonly weather: WeatherService) {}

  @Put('attendances/:id/barometer')
  @Header('Cache-Control', 'no-store')
  calibrate(
    @Req() req: AuthenticatedRequest,
    @Param('id') attendanceId: string,
    @Body() body: unknown,
  ) {
    return this.weather.calibrate(
      req.user.id,
      id(attendanceId),
      input(calibrationSchema, body),
    );
  }

  @Put('incidents/:id/pressure')
  @Header('Cache-Control', 'no-store')
  pressure(
    @Req() req: AuthenticatedRequest,
    @Param('id') incidentId: string,
    @Body() body: unknown,
  ) {
    return this.weather.recordIncidentPressure(
      req.user.id,
      id(incidentId),
      input(incidentPressureSchema, body),
    );
  }

  @Get('incidents/:id/height')
  @Header('Cache-Control', 'no-store')
  height(@Req() req: AuthenticatedRequest, @Param('id') incidentId: string) {
    return this.weather.height(req.user.id, id(incidentId));
  }

  @Get('sites/:siteId/weather/pressure')
  @Header('Cache-Control', 'no-store')
  series(
    @Req() req: AuthenticatedRequest,
    @Param('siteId') siteId: string,
    @Query() query: unknown,
  ) {
    const range = input(rangeSchema, query);
    return this.weather.pressureSeries(
      req.user.id,
      id(siteId),
      Date.parse(range.from),
      Date.parse(range.to),
    );
  }
}
