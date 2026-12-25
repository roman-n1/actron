import actron from 'libactron_smoke_napi.so';

@Entry
@Component
struct ActronNativeSmoke {
  @State private status: string = 'Ready';
  @State private running: boolean = false;
  @State private successfulRuns: number = 0;

  private async run(): Promise<void> {
    if (this.running) {
      return;
    }
    this.running = true;
    this.status = 'Running';
    try {
      const passed: boolean = await actron.runSmoke();
      if (passed) {
        this.successfulRuns += 1;
        this.status = 'Actron smoke passed';
      } else {
        this.status = 'Actron smoke failed';
      }
    } catch (error) {
      this.status = 'Could not run Actron smoke';
    } finally {
      this.running = false;
    }
  }

  build() {
    Column({ space: 16 }) {
      Text(this.status)
      Text('Successful runs: ' + this.successfulRuns)
      Button('Run Actron smoke')
        .enabled(this.running === false)
        .onClick(() => {
          void this.run();
        })
    }
    .width('100%')
    .height('100%')
    .justifyContent(FlexAlign.Center)
  }
}
