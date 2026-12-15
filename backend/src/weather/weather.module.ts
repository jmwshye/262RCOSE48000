import { Module } from '@nestjs/common';
import { AuthModule } from '../auth/auth.module.js';
import { DatabaseModule } from '../database.module.js';
import { WeatherController } from './weather.controller.js';
import { WeatherService } from './weather.service.js';
import { WeatherWorker } from './weather.worker.js';

@Module({
  imports: [DatabaseModule, AuthModule],
  controllers: [WeatherController],
  providers: [WeatherService, WeatherWorker],
})
export class WeatherModule {}
