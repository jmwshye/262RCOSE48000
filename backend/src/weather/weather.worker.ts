import {
  Injectable,
  Logger,
  type BeforeApplicationShutdown,
  type OnModuleInit,
} from '@nestjs/common';
import { WeatherService } from './weather.service.js';

/** 기상청 발표가 늦은 보정·추정을 30초마다 다시 본다. 스위치가 꺼져 있으면 돌지 않는다 */
@Injectable()
export class WeatherWorker implements OnModuleInit, BeforeApplicationShutdown {
  private readonly logger = new Logger(WeatherWorker.name);
  private timer?: NodeJS.Timeout;
  private work?: Promise<void>;

  constructor(private readonly weather: WeatherService) {}

  onModuleInit() {
    if (!this.weather.client) return;
    this.timer = setInterval(() => this.tick(), 30_000);
    this.timer.unref();
  }

  private tick() {
    this.work ??= this.weather
      .processPending()
      .catch(() => {
        this.logger.warn(
          '기상청 기준 기압 처리 실패. 다음 주기에 재시도합니다.',
        );
      })
      .finally(() => {
        this.work = undefined;
      });
  }

  async beforeApplicationShutdown() {
    if (this.timer) clearInterval(this.timer);
    await this.work;
  }
}
