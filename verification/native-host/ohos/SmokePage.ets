import actron from 'libactron_smoke_napi.so';

@Entry
@Component
struct ActronNativeSmoke {
  @State private status: string = 'Ready';
  @State private running: boolean = false;

  private async run(): Promise<void> {
    this.running = true;
    this.status = 'Running';
    try {
      const passed: boolean = await actron.runSmoke();
      this.status = passed ? 'Actron smoke passed' : 'Actron smoke failed';
    } catch (error) {
      this.status = 'Could not run Actron smoke';
    } finally {
      this.running = false;
    }
  }

  build() {
    Column({ space: 16 }) {
      Text(this.status)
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
